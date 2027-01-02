package com.varun.obsidian.core.social.discord

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.annotation.Keep
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import com.varun.obsidian.BuildConfig

/** One worker owns the SDK. Local RPC and explicitly authorized OAuth use separate native clients. */
internal class DiscordLocalPresence(context: Context) {
    private val appContext = context.applicationContext
    val supported: Boolean get() = DiscordHost.supported
    private val generation = AtomicLong()
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "Obsidian-Discord-RPC").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private var handle = 0L
    private var sessionBearer: String? = null
    private var sessionAccount = 0L
    private var active: Request? = null
    private var next: Request? = null
    private var deadline = 0L
    private var scheduled = false
    private var closeAt = 0L
    private class Request(val id: Long, val bearer: String?, val accountId: Long, val title: String, val artist: String, val art: String?,
        val alt: String?, val start: Long, val end: Long, val url: String?, val done: (DiscordPresenceResult) -> Unit)

    fun publish(title: String, artist: String, artwork: String?, artworkText: String?,
                startMs: Long, endMs: Long, buttonUrl: String?, onResult: (DiscordPresenceResult) -> Unit) {
        enqueue(null, 0L, title, artist, artwork, artworkText, startMs, endMs, buttonUrl, onResult)
    }

    fun publishLinked(accessToken: String, expectedAccountId: String, title: String, artist: String, artwork: String?,
                      artworkText: String?, startMs: Long, endMs: Long, buttonUrl: String?,
                      onResult: (DiscordPresenceResult) -> Unit) {
        val account = expectedAccountId.toULongOrNull()?.toLong() ?: 0L
        if (accessToken.isBlank() || account == 0L) {
            clear()
            onResult(DiscordPresenceResult.IDENTITY_MISMATCH)
            return
        }
        enqueue(accessToken, account, title, artist, artwork, artworkText, startMs, endMs, buttonUrl, onResult)
    }

    private fun enqueue(bearer: String?, accountId: Long, title: String, artist: String, artwork: String?,
                        artworkText: String?, startMs: Long, endMs: Long, buttonUrl: String?,
                        onResult: (DiscordPresenceResult) -> Unit) {
        val request = Request(generation.incrementAndGet(), bearer, accountId, title, artist, artwork, artworkText,
            startMs, endMs, buttonUrl, onResult)
        worker.execute {
            if (request.id != generation.get()) return@execute
            next = request
            closeAt = 0
            if (active == null) dispatch()
        }
    }

    fun clear() {
        val id = generation.incrementAndGet()
        worker.execute {
            if ((active?.id ?: 0) > id || (next?.id ?: 0) > id) return@execute
            active = null
            next = null
            if (handle != 0L) {
                DiscordNative.clear(handle)
                // Flush the clear to the installed client before releasing transport resources.
                closeAt = SystemClock.elapsedRealtime() + 600
                schedule(40)
            }
        }
    }

    private fun dispatch() {
        val r = next ?: return
        next = null
        if (r.id != generation.get()) return
        val ok = try {
            val alreadyLinked = handle != 0L && r.bearer != null && r.bearer == sessionBearer && sessionAccount == r.accountId
            if ((r.bearer == null && !discordInstalled()) || (!alreadyLinked && !DiscordHost.prepare(r.bearer != null)) || !DiscordHost.loadBridge()) false
            else {
                // Recreate on account/token/mode changes; old metadata and transport never cross over.
                if (handle != 0L && (sessionBearer != r.bearer || sessionAccount != r.accountId)) discard()
                if (handle == 0L) {
                    val bytes = r.bearer?.toByteArray()
                    try {
                        handle = DiscordNative.create(DiscordRpcPayloadBuilder.APPLICATION_ID.toLong(), bytes, r.accountId)
                    } finally { bytes?.fill(0) }
                    sessionBearer = r.bearer
                    sessionAccount = r.accountId
                }
                handle != 0L && DiscordNative.update(handle, r.title.toByteArray(), r.artist.toByteArray(),
                    r.art?.toByteArray(), r.alt?.toByteArray(), r.start, r.end, r.url?.toByteArray())
            }
        } catch (_: LinkageError) { false } catch (_: RuntimeException) { false }
        if (!ok) {
            discard()
            if (r.id == generation.get()) r.done(DiscordPresenceResult.SDK_UNAVAILABLE)
            return
        }
        active = r
        deadline = SystemClock.elapsedRealtime() + if (r.bearer != null) 35_000 else 15_000
        schedule(30)
    }

    private fun discordInstalled(): Boolean = try {
        @Suppress("DEPRECATION")
        appContext.packageManager.getApplicationInfo("com.discord", 0).enabled
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) { false }
      catch (_: SecurityException) { false }

    private fun discard() {
        if (handle != 0L) {
            DiscordNative.clear(handle)
            DiscordNative.close(handle)
            handle = 0L
            sessionBearer = null
            sessionAccount = 0L
        }
        active = null
        closeAt = 0L
    }

    private fun schedule(afterMs: Long) {
        if (scheduled || handle == 0L) return
        scheduled = true
        worker.schedule({
            scheduled = false
            tick()
        }, afterMs, TimeUnit.MILLISECONDS)
    }

    private fun tick() {
        if (handle == 0L) return
        val now = SystemClock.elapsedRealtime()
        val result = DiscordNative.pump(handle)
        if (closeAt > 0 && now >= closeAt) {
            DiscordNative.close(handle)
            handle = 0L
            sessionBearer = null
            sessionAccount = 0L
            closeAt = 0
            return
        }
        val current = active
        if (current != null && (result != 0 || now >= deadline)) {
            active = null
            val receipt = when (result) {
                1 -> DiscordPresenceResult.LOCAL_ACCEPTED
                2 -> DiscordPresenceResult.LINKED_ECHOED
                3 -> DiscordPresenceResult.LINKED_ACCEPTED_NO_ECHO
                -2 -> DiscordPresenceResult.IDENTITY_MISMATCH
                -1 -> DiscordPresenceResult.UPDATE_REJECTED
                else -> DiscordPresenceResult.UPDATE_TIMEOUT
            }
            if (result <= 0) discard()
            if (current.id == generation.get()) current.done(receipt)
            if (next != null) dispatch()
        }
        // Poll quickly only with work outstanding. No SDK, callbacks or timer when disabled.
        schedule(if (active != null || closeAt > 0) 80 else 800)
    }
}

/** The vendor helper needs the host Activity; linked optionally so builds without the proprietary AAR still work. */
internal object DiscordHost {
    @Volatile private var host = java.lang.ref.WeakReference<Activity>(null)
    @Volatile private var prepared = java.lang.ref.WeakReference<Activity>(null)
    @Volatile private var contextInitialized = false
    val supported: Boolean get() {
        if (!BuildConfig.DISCORD_SDK_INCLUDED) return false
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        return abis.firstOrNull() in setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    }
    fun attach(activity: Activity) { host = java.lang.ref.WeakReference(activity) }
    fun detach(activity: Activity): Boolean {
        if (host.get() === activity) {
            host.clear()
            prepared.clear()
            return true
        }
        return false
    }
    // Do not even load the SDK on normal application startup with sharing turned off.
    fun prepare(linked: Boolean): Boolean {
        if (!supported) return false
        val activity = host.get()?.takeUnless { it.isDestroyed || it.isFinishing }
        // Android SDK keeps its application context after the UI is destroyed. Linked network
        // clients may reconnect/refresh during background playback without attaching to a dead
        // Activity. The direct local RPC service still requires the currently live host Activity.
        if (activity == null) return linked && contextInitialized
        if (prepared.get() === activity) return true
        return try {
            Class.forName("com.discord.socialsdk.DiscordSocialSdkInit").getMethod(
                "setEngineActivity", Activity::class.java).invoke(null, activity)
            prepared = java.lang.ref.WeakReference(activity)
            contextInitialized = true
            true
        } catch (_: ReflectiveOperationException) { false } catch (_: LinkageError) { false }
          catch (_: SecurityException) { false }
    }
    private val loaded by lazy {
        try {
            System.loadLibrary("discord_partner_sdk")
            System.loadLibrary("obsidian_discord")
            true
        } catch (_: LinkageError) { false } catch (_: SecurityException) { false }
    }
    fun loadBridge() = loaded
}

@Keep
internal object DiscordNative {
    external fun create(appId: Long, bearer: ByteArray?, expectedAccountId: Long): Long
    external fun update(handle: Long, title: ByteArray, artist: ByteArray, art: ByteArray?,
                        alt: ByteArray?, start: Long, end: Long, url: ByteArray?): Boolean
    external fun pump(handle: Long): Int
    external fun clear(handle: Long)
    external fun close(handle: Long)
}
