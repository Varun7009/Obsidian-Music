package com.varun.obsidian.core.data.local

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.varun.obsidian.core.components.SketchTransitionTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class TrackTransitionPreferenceTest {

    @Test
    fun `track transition style parser defaults to SKETCH and maps shatter, sketch, and classic aliases`() {
        assertEquals(TrackTransitionStyle.SKETCH, TrackTransitionStyle.fromName(null))
        assertEquals(TrackTransitionStyle.SKETCH, TrackTransitionStyle.fromName(""))
        assertEquals(TrackTransitionStyle.SKETCH, TrackTransitionStyle.fromName("unknown_value"))
        assertEquals(TrackTransitionStyle.SKETCH, TrackTransitionStyle.fromName("sketch"))
        assertEquals(TrackTransitionStyle.SKETCH, TrackTransitionStyle.fromName("NEW"))

        assertEquals(TrackTransitionStyle.SHATTER, TrackTransitionStyle.fromName("SHATTER"))
        assertEquals(TrackTransitionStyle.SHATTER, TrackTransitionStyle.fromName("shatter_wave"))
        assertEquals(TrackTransitionStyle.SHATTER, TrackTransitionStyle.fromName("3d_shatter"))

        assertEquals(TrackTransitionStyle.CLASSIC, TrackTransitionStyle.fromName("CLASSIC"))
        assertEquals(TrackTransitionStyle.CLASSIC, TrackTransitionStyle.fromName("classic"))
        assertEquals(TrackTransitionStyle.CLASSIC, TrackTransitionStyle.fromName("normal"))
        assertEquals(TrackTransitionStyle.CLASSIC, TrackTransitionStyle.fromName("older"))
    }

    @Test
    fun `track transition style defaults to SKETCH and persists across simulated app restart`() {
        val backing = mutableMapOf<String, Any>()
        var commitCount = 0
        val sharedContext = createPrefsContext(backing) { commitCount += 1 }

        val firstLaunch = UserPreferencesManager(sharedContext)
        assertEquals(TrackTransitionStyle.SKETCH, firstLaunch.trackTransitionStyle)
        assertEquals(TrackTransitionStyle.SKETCH, firstLaunch.trackTransitionStyleFlow.value)

        // User chooses the normal/older option in Settings -> Appearance
        firstLaunch.trackTransitionStyle = TrackTransitionStyle.CLASSIC
        assertTrue("Preference write should use synchronous commit()", commitCount >= 1)
        assertEquals(TrackTransitionStyle.CLASSIC, firstLaunch.trackTransitionStyle)
        assertEquals(TrackTransitionStyle.CLASSIC, firstLaunch.trackTransitionStyleFlow.value)

        // Simulate full process kill + cold relaunch with same backing SharedPreferences
        val relaunched = UserPreferencesManager(sharedContext)
        assertEquals(TrackTransitionStyle.CLASSIC, relaunched.trackTransitionStyle)
        assertEquals(TrackTransitionStyle.CLASSIC, relaunched.trackTransitionStyleFlow.value)

        // Switching to 3D Shatter Wave also persists across restart
        relaunched.trackTransitionStyle = TrackTransitionStyle.SHATTER
        val secondRelaunch = UserPreferencesManager(sharedContext)
        assertEquals(TrackTransitionStyle.SHATTER, secondRelaunch.trackTransitionStyle)
        assertEquals(TrackTransitionStyle.SHATTER, secondRelaunch.trackTransitionStyleFlow.value)

        // Switching back to Sketch also persists across restart
        secondRelaunch.trackTransitionStyle = TrackTransitionStyle.SKETCH
        val thirdRelaunch = UserPreferencesManager(sharedContext)
        assertEquals(TrackTransitionStyle.SKETCH, thirdRelaunch.trackTransitionStyle)
        assertEquals(TrackTransitionStyle.SKETCH, thirdRelaunch.trackTransitionStyleFlow.value)
    }

    @Test
    fun `track transition direction resolves direct picks up-to-down and skip directions correctly`() {
        assertEquals(
            com.varun.obsidian.core.playback.TrackTransitionDirection.PICK_UP_TO_DOWN,
            com.varun.obsidian.core.playback.TrackTransitionDirection.forDirectSelection(isTrackSwitch = true, fallbackDirection = 1),
        )
        assertEquals(
            1,
            com.varun.obsidian.core.playback.TrackTransitionDirection.forDirectSelection(isTrackSwitch = false, fallbackDirection = 1),
        )
        assertEquals(
            com.varun.obsidian.core.playback.TrackTransitionDirection.NEUTRAL,
            com.varun.obsidian.core.playback.TrackTransitionDirection.forDirectSelection(isTrackSwitch = false, fallbackDirection = 0),
        )
    }

    @Test
    fun `sketch timeline progress stays bounded`() {
        assertEquals(0f, SketchTransitionTimeline.progressFractionFromMix(-0.5f), 0.0001f)
        assertEquals(1f, SketchTransitionTimeline.progressFractionFromMix(1.5f), 0.0001f)
    }

    private fun createPrefsContext(
        backing: MutableMap<String, Any>,
        onCommit: () -> Unit,
    ): Context {
        var editorProxy: SharedPreferences.Editor? = null
        editorProxy = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { _, method, args ->
            when (method.name) {
                "putBoolean" -> { backing[args[0] as String] = args[1] as Boolean; editorProxy }
                "putString" -> { backing[args[0] as String] = args[1] as String; editorProxy }
                "putInt" -> { backing[args[0] as String] = args[1] as Int; editorProxy }
                "putFloat" -> { backing[args[0] as String] = args[1] as Float; editorProxy }
                "putStringSet" -> { backing[args[0] as String] = args[1] as Set<*>; editorProxy }
                "remove" -> { backing.remove(args[0] as String); editorProxy }
                "commit" -> { onCommit(); true }
                "apply" -> null
                else -> null
            }
        } as SharedPreferences.Editor

        val prefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getBoolean" -> backing[args[0] as String] as? Boolean ?: (args[1] as Boolean)
                "getString" -> backing[args[0] as String] as? String ?: (args[1] as? String)
                "getInt" -> backing[args[0] as String] as? Int ?: (args[1] as Int)
                "getFloat" -> backing[args[0] as String] as? Float ?: (args[1] as Float)
                "getLong" -> backing[args[0] as String] as? Long ?: (args[1] as Long)
                "getStringSet" -> backing[args[0] as String] as? Set<String> ?: (args[1] as? Set<String>)
                "contains" -> backing.containsKey(args[0] as String)
                "edit" -> editorProxy
                else -> null
            }
        } as SharedPreferences

        return object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
            override fun getApplicationContext(): Context = this
        }
    }
}
