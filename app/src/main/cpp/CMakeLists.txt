cmake_minimum_required(VERSION 3.22.1)
project("obsidian" C)

set(FLAC_DIR ${CMAKE_CURRENT_SOURCE_DIR}/flac)

# ── libFLAC (LGPL/Xiph — see flac/COPYING.LGPL) ──────────────────────────────
# Curated subset for FLAC encode/decode of raw PCM ↔ native FLAC files.
# Intrinsics-accelerated files are intentionally excluded: the plain C paths in
# fixed.c/lpc.c are auto-dispatched by cpu.c and are plenty fast for realtime.
add_library(flac STATIC
    flac/libFLAC/bitmath.c
    flac/libFLAC/bitreader.c
    flac/libFLAC/bitwriter.c
    flac/libFLAC/cpu.c
    flac/libFLAC/crc.c
    flac/libFLAC/fixed.c
    flac/libFLAC/float.c
    flac/libFLAC/format.c
    flac/libFLAC/lpc.c
    flac/libFLAC/md5.c
    flac/libFLAC/memory.c
    flac/libFLAC/metadata_iterators.c
    flac/libFLAC/metadata_object.c
    flac/libFLAC/stream_decoder.c
    flac/libFLAC/stream_encoder.c
    flac/libFLAC/stream_encoder_framing.c
    flac/libFLAC/window.c
)

target_include_directories(flac PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${FLAC_DIR}
    ${FLAC_DIR}/include
    ${FLAC_DIR}/libFLAC/include
)

target_compile_definitions(flac PRIVATE
    FLAC__HAS_OGG=0
    PACKAGE_VERSION="1.5.0"
    # Bionic provides lround() — do not let lpc.c define a conflicting static copy.
    HAVE_LROUND=1
)

# PRIu64 and friends are used in debug diagnostics inside libFLAC; force-include
# inttypes.h so they are always defined regardless of per-file include order.
target_compile_options(flac PRIVATE -O2 -include inttypes.h)

# ── JNI wrapper ───────────────────────────────────────────────────────────────
add_library(obsidian_flac SHARED obsidian_flac.c)

target_include_directories(obsidian_flac PRIVATE
    ${FLAC_DIR}/include
)

target_link_libraries(obsidian_flac PRIVATE
    flac
    log
)

# ── 16 KB page-size compatibility (Android 15+ devices) ──────────────────────
# Google Play requires native libraries to be 16 KB ELF-aligned on 16 KB-page
# devices while remaining fully compatible with traditional 4 KB pages. NDK r28+
# defaults to this; on NDK r27 the linker flags must be explicit:
target_link_options(obsidian_flac PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)


# Optional official Discord Social SDK. Android's AAR exports all four ABIs
# through Prefab and is built for Android NDK 27. The original FLAC target
# above remains unchanged; only the presence bridge needs C++20.
option(OBSIDIAN_DISCORD_SDK_INCLUDED "Build the official Discord presence bridge" OFF)
if(OBSIDIAN_DISCORD_SDK_INCLUDED)
    enable_language(CXX)
    find_package(discord_partner_sdk REQUIRED CONFIG)
    add_library(obsidian_discord SHARED discord_bridge.cpp)
    target_compile_features(obsidian_discord PRIVATE cxx_std_20)
    target_link_libraries(obsidian_discord PRIVATE
        discord_partner_sdk::discord_partner_sdk
        log
    )
    target_link_options(obsidian_discord PRIVATE
        -Wl,-z,max-page-size=16384
        -Wl,-z,common-page-size=16384
    )
endif()
