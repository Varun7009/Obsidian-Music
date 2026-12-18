/*
 * Obsidian FLAC JNI bridge.
 *
 * Encoder: Kotlin streams decoded interleaved PCM in — 16-bit LE, or 3-byte LE
 * signed samples for a 24-bit encoder — libFLAC writes a native FLAC file
 * directly (level-5 compression). Decoder: file → raw PCM file, used for
 * on-device round-trip verification and future local playback paths.
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#include "FLAC/stream_encoder.h"
#include "FLAC/stream_decoder.h"

#define TAG "ObsidianFlac"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

/* ── Encoder ──────────────────────────────────────────────────────────────── */

JNIEXPORT jlong JNICALL
Java_com_varun_obsidian_core_audio_FlacNative_flacCreateEncoder(
        JNIEnv *env, jclass clazz,
        jstring path, jint sampleRate, jint channels, jint bitsPerSample, jint compressionLevel) {
    const char *cPath = (*env)->GetStringUTFChars(env, path, NULL);
    if (cPath == NULL) return 0;

    FLAC__StreamEncoder *enc = FLAC__stream_encoder_new();
    if (enc == NULL) {
        (*env)->ReleaseStringUTFChars(env, path, cPath);
        return 0;
    }
    FLAC__stream_encoder_set_channels(enc, (uint32_t) channels);
    FLAC__stream_encoder_set_bits_per_sample(enc, (uint32_t) bitsPerSample);
    FLAC__stream_encoder_set_sample_rate(enc, (uint32_t) sampleRate);
    FLAC__stream_encoder_set_compression_level(enc, (uint32_t) compressionLevel);

    FLAC__StreamEncoderInitStatus status =
            FLAC__stream_encoder_init_file(enc, cPath, NULL, NULL);
    (*env)->ReleaseStringUTFChars(env, path, cPath);

    if (status != FLAC__STREAM_ENCODER_INIT_STATUS_OK) {
        LOGW("encoder init failed: %d", (int) status);
        FLAC__stream_encoder_delete(enc);
        return 0;
    }
    return (jlong) (intptr_t) enc;
}

JNIEXPORT jboolean JNICALL
Java_com_varun_obsidian_core_audio_FlacNative_flacWritePcm(
        JNIEnv *env, jclass clazz,
        jlong handle, jbyteArray pcm, jint sampleCount) {
    FLAC__StreamEncoder *enc = (FLAC__StreamEncoder *) (intptr_t) handle;
    if (enc == NULL || sampleCount <= 0) return JNI_FALSE;

    const uint32_t bits = FLAC__stream_encoder_get_bits_per_sample(enc);

    /* sampleCount counts TOTAL interleaved samples (frames × channels).
     * FLAC__stream_encoder_process_interleaved expects the PER-CHANNEL count
     * (frames): "if encoding two channels, 1000 samples corresponds to a
     * buffer of 2000 values". Passing the total made libFLAC read past the
     * end of the buffer (SIGSEGV) for any multi-channel stream. */
    const uint32_t channels = FLAC__stream_encoder_get_channels(enc);
    if (channels == 0 || (sampleCount % (jint) channels) != 0) return JNI_FALSE;
    const uint32_t frames = (uint32_t) (sampleCount / (jint) channels);

    jsize byteLen = (*env)->GetArrayLength(env, pcm);
    if (bits == 24) {
        /* 3-byte little-endian signed samples (the PCM_24BIT_PACKED layout).
         * The Kotlin layer converts every decoded PCM encoding to this wire
         * format; libFLAC then receives true 24-bit samples. */
        if (byteLen < sampleCount * 3) return JNI_FALSE;
    } else {
        if (byteLen < sampleCount * 2) return JNI_FALSE; /* 16-bit samples expected */
    }

    jbyte *buf = (*env)->GetByteArrayElements(env, pcm, NULL);
    if (buf == NULL) return JNI_FALSE;

    FLAC__int32 *interleaved = (FLAC__int32 *) malloc(sizeof(FLAC__int32) * (size_t) sampleCount);
    if (interleaved == NULL) {
        (*env)->ReleaseByteArrayElements(env, pcm, buf, JNI_ABORT);
        return JNI_FALSE;
    }

    if (bits == 24) {
        /* 3-byte LE signed → FLAC int32 sample domain (sign-extend 24→32). */
        for (jint i = 0; i < sampleCount; i++) {
            const int32_t s = ((int32_t) buf[i * 3 + 2] << 16) |
                              (((uint8_t) buf[i * 3 + 1]) << 8) |
                              ((uint8_t) buf[i * 3]);
            interleaved[i] = s;
        }
    } else {
        /* Little-endian int16 → FLAC int32 sample domain. */
        for (jint i = 0; i < sampleCount; i++) {
            int16_t s = (int16_t) (((uint8_t) buf[i * 2]) | (((uint8_t) buf[i * 2 + 1]) << 8));
            interleaved[i] = (FLAC__int32) s;
        }
    }

    FLAC__bool ok = FLAC__stream_encoder_process_interleaved(enc, interleaved, frames);

    free(interleaved);
    (*env)->ReleaseByteArrayElements(env, pcm, buf, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_varun_obsidian_core_audio_FlacNative_flacFinishEncoder(
        JNIEnv *env, jclass clazz, jlong handle) {
    FLAC__StreamEncoder *enc = (FLAC__StreamEncoder *) (intptr_t) handle;
    if (enc == NULL) return JNI_FALSE;
    FLAC__bool ok = FLAC__stream_encoder_finish(enc);
    FLAC__stream_encoder_delete(enc);
    return ok ? JNI_TRUE : JNI_FALSE;
}

/* ── Integrity probe: parse STREAMINFO without touching the audio ─────────── */
/*
 * The probe is metadata-only, but libFLAC's init_file() REQUIRES a non-NULL write
 * callback (stream_decoder.c: "0 == write_callback -> INVALID_CALLBACKS"). This
 * no-op satisfies that contract; decoded PCM is deliberately not retained.
 */
static FLAC__StreamDecoderWriteStatus probe_write_cb(
        const FLAC__StreamDecoder *decoder,
        const FLAC__Frame *frame,
        const FLAC__int32 *const buffer[],
        void *client_data) {
    (void) decoder;
    (void) frame;
    (void) buffer;
    (void) client_data;
    return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
}

/* A probe context collects the STREAMINFO metadata block. */
typedef struct {
    int seen;
    uint32_t sampleRate;
    uint32_t channels;
    uint32_t bitsPerSample;
    uint64_t totalSamples;
} ProbeContext;

static void probe_metadata_cb(
        const FLAC__StreamDecoder *decoder,
        const FLAC__StreamMetadata *metadata,
        void *client) {
    ProbeContext *pc = (ProbeContext *) client;
    if (pc == NULL || metadata->type != FLAC__METADATA_TYPE_STREAMINFO) return;
    pc->sampleRate = metadata->data.stream_info.sample_rate;
    pc->channels = metadata->data.stream_info.channels;
    pc->bitsPerSample = metadata->data.stream_info.bits_per_sample;
    pc->totalSamples = metadata->data.stream_info.total_samples;
    pc->seen = 1;
}

static void probe_error_cb(
        const FLAC__StreamDecoder *decoder,
        FLAC__StreamDecoderErrorStatus status,
        void *client) {
    (void) decoder; (void) client;
    /* Recovery errors are common at tail for truncated files; only log. */
    LOGW("probe error status: %d", (int) status);
}

/*
 * Class:     com_varun_obsidian_core_audio_FlacNative
 * Method:    flacProbeFormat
 * Signature: (Ljava/lang/String;[J)I
 *
 * Three-state result — the caller MUST distinguish them:
 *   PROBE_OK       (0): file parsed as FLAC; out = [sr, ch, bits, totalSamples].
 *                       totalSamples == 0 is the unfinalized-STREAMINFO signature
 *                       of the pre-fix corrupt encoder — caller rejects THAT case.
 *   PROBE_NOT_FLAC (1): file parsed cleanly but is not a valid FLAC stream
 *                       (magic mismatch / malformed metadata) -> genuinely corrupt.
 *   PROBE_ERROR    (2): the PROBE ITSELF failed (init error, OOM, I/O, null args).
 *                       Says nothing about the file's validity — caller must NOT
 *                       delete cached audio on this result.
 */
JNIEXPORT jint JNICALL
Java_com_varun_obsidian_core_audio_FlacNative_flacProbeFormat(
        JNIEnv *env, jclass clazz,
        jstring path, jlongArray out) {
    const char *cPath = (*env)->GetStringUTFChars(env, path, NULL);
    if (cPath == NULL) return 2; /* PROBE_ERROR — jenv failure, no file verdict */

    FLAC__StreamDecoder *dec = FLAC__stream_decoder_new();
    if (dec == NULL) {
        (*env)->ReleaseStringUTFChars(env, path, cPath);
        return 2; /* PROBE_ERROR — allocator failure, not a file verdict */
    }

    ProbeContext pc;
    memset(&pc, 0, sizeof(pc));
    FLAC__StreamDecoderInitStatus status = FLAC__stream_decoder_init_file(
            dec, cPath, probe_write_cb, probe_metadata_cb, probe_error_cb, &pc);
    (*env)->ReleaseStringUTFChars(env, path, cPath);
    if (status != FLAC__STREAM_DECODER_INIT_STATUS_OK) {
        LOGW("probe init failed (%d) — inconclusive, not a file verdict", (int) status);
        FLAC__stream_decoder_delete(dec);
        return 2; /* PROBE_ERROR — includes ERROR_OPENING_FILE (I/O) */
    }

    /* Process until the metadata block is delivered; stop after that. */
    FLAC__stream_decoder_process_until_end_of_metadata(dec);
    FLAC__StreamDecoderState st = FLAC__stream_decoder_get_state(dec);
    FLAC__stream_decoder_finish(dec);
    FLAC__stream_decoder_delete(dec);

    /* libFLAC fires the metadata callback only after it has validated the "fLaC"
       marker and parsed STREAMINFO, so pc.seen == 0 means the file never presented
       a valid FLAC stream header — a genuine file verdict (NOT_FLAC). The only
       probe-side exceptions are decoder resource failures: */
    if (!pc.seen) {
        if (st == FLAC__STREAM_DECODER_MEMORY_ALLOCATION_ERROR
                || st == FLAC__STREAM_DECODER_ABORTED) {
            /* ABORTED at metadata stage = read callback/IO abort: inconclusive. */
            return 2; /* PROBE_ERROR — not a verdict on the file */
        }
        return 1; /* PROBE_NOT_FLAC — malformed or non-FLAC content */
    }

    jlong vals[4];
    vals[0] = (jlong) pc.sampleRate;
    vals[1] = (jlong) pc.channels;
    vals[2] = (jlong) pc.bitsPerSample;
    vals[3] = (jlong) pc.totalSamples;
    (*env)->SetLongArrayRegion(env, out, 0, 4, vals);
    return 0; /* PROBE_OK */
}

/* ── Full-decode verification (integrity gate for freshly transcoded files) ── */
/* Streams every frame through the decoder with a no-op write callback and counts
 * decoded frames + fatal errors. Decoded PCM is NOT retained. */
typedef struct {
    uint64_t totalFrames;
    int decodeErrors; /* fatal libFLAC error-callback statuses */
} VerifyContext;

static FLAC__StreamDecoderWriteStatus verify_write_cb(
        const FLAC__StreamDecoder *decoder,
        const FLAC__Frame *frame,
        const FLAC__int32 *const buffer[],
        void *client_data) {
    (void) decoder;
    (void) buffer;
    VerifyContext *vc = (VerifyContext *) client_data;
    if (vc == NULL || frame == NULL) return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
    vc->totalFrames += frame->header.blocksize; /* per-channel frames */
    return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
}

static void verify_error_cb(
        const FLAC__StreamDecoder *decoder,
        FLAC__StreamDecoderErrorStatus status,
        void *client_data) {
    (void) decoder;
    VerifyContext *vc = (VerifyContext *) client_data;
    /* Strict gate: self-produced FLAC must decode with ZERO error callbacks of any
     * kind (LOST_SYNC / BAD_HEADER / FRAME_CRC_MISMATCH / UNPARSEABLE_STREAM). */
    if (vc != NULL) {
        vc->decodeErrors++;
    }
    LOGW("verify error status: %d", (int) status);
}

/*
 * Class:     com_varun_obsidian_core_audio_FlacNative
 * Method:    flacVerifyFile
 * Signature: (Ljava/lang/String;[J)I
 *
 * Fully decodes [path] (no PCM retention) and reports integrity.
 * Returns VERIFY_OK (0) / VERIFY_CORRUPT (1) / VERIFY_PROBE_ERROR (2).
 * On VERIFY_OK, out[0] = decoded frame count (per-channel samples).
 *
 * VERIFY_CORRUPT is only returned for genuine file verdicts: missing STREAMINFO,
 * decode errors, zero frames decoded, or finalize failure. Every probe-side
 * failure (init/open/IO/OOM/abort) returns VERIFY_PROBE_ERROR — the caller must
 * NOT delete the file on that result. STREAMINFO-vs-decoded length cross-check
 * is done by the Kotlin caller combining this with flacProbeFormat.
 */
JNIEXPORT jint JNICALL
Java_com_varun_obsidian_core_audio_FlacNative_flacVerifyFile(
        JNIEnv *env, jclass clazz,
        jstring path, jlongArray out) {
    const char *cPath = (*env)->GetStringUTFChars(env, path, NULL);
    if (cPath == NULL) return 2;

    FLAC__StreamDecoder *dec = FLAC__stream_decoder_new();
    if (dec == NULL) {
        (*env)->ReleaseStringUTFChars(env, path, cPath);
        return 2;
    }

    VerifyContext vc;
    memset(&vc, 0, sizeof(vc));
    FLAC__StreamDecoderInitStatus status = FLAC__stream_decoder_init_file(
            dec, cPath, verify_write_cb, NULL, verify_error_cb, &vc);
    (*env)->ReleaseStringUTFChars(env, path, cPath);
    if (status != FLAC__STREAM_DECODER_INIT_STATUS_OK) {
        LOGW("verify init failed (%d) — inconclusive, not a file verdict", (int) status);
        FLAC__stream_decoder_delete(dec);
        return 2;
    }

    FLAC__bool processed = FLAC__stream_decoder_process_until_end_of_stream(dec);
    FLAC__StreamDecoderState st = FLAC__stream_decoder_get_state(dec);
    FLAC__bool finished = FLAC__stream_decoder_finish(dec);
    FLAC__stream_decoder_delete(dec);

    if (st == FLAC__STREAM_DECODER_MEMORY_ALLOCATION_ERROR
            || st == FLAC__STREAM_DECODER_ABORTED) {
        return 2; /* decoder-side failure: inconclusive, not a file verdict */
    }

    if (!processed || vc.decodeErrors > 0
            || st != FLAC__STREAM_DECODER_END_OF_STREAM
            || vc.totalFrames == 0 || !finished) {
        return 1; /* genuine corruption: errors / truncation / no audio frames */
    }

    if (out != NULL) {
        jlong frames = (jlong) vc.totalFrames;
        (*env)->SetLongArrayRegion(env, out, 0, 1, &frames);
    }
    return 0;
}
