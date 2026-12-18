# Package / keep rules
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }

# ── Kotlin coroutines ──
-dontwarn kotlinx.coroutines.**
-keepclassmembers class kotlinx.coroutines.internal.** { *; }

# ── OkHttp / Okio ──
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase
-dontwarn org.codehaus.mojo.animal_sniffer.*

# ── Retrofit / Gson (network models) ──
-keepattributes AnnotationDefault
-dontwarn retrofit2.**
-keepclassmembers,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keepclassmembers,allowobfuscation class * { @com.google.gson.annotations.SerializedName <fields>; }
-dontwarn com.google.gson.**

# ── org.json ──
-dontwarn org.json.**

# ── Media3 / ExoPlayer ──
-dontwarn androidx.media3.**
-keep class androidx.media3.common.** { *; }
-keep class androidx.media3.exoplayer.ext.** { *; }
-keep class androidx.media3.decoder.** { *; }

# ── Stream extractor (reflection-heavy) ──
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.schabi.newpipe.**
-dontwarn com.github.maxrave-dev.**
-dontwarn org.jetbrains.annotations.**

# ── Coil ──
-dontwarn coil.**
-keep class coil.** { *; }

# ── Hilt / Room / WorkManager ──
-dontwarn dagger.hilt.**
-keep class dagger.hilt.internal.** { *; }
-keep class androidx.room.** { *; }
-keep class androidx.work.** { *; }
-keep class * extends androidx.work.CoroutineWorker
-keep class * extends androidx.work.ListenableWorker { <init>(...); }

# ── Haze ──
-dontwarn dev.chrisbanes.haze.**

# ── AppAuth ──
-keep class net.openid.appauth.** { *; }
-dontwarn net.openid.appauth.**

# ── Cupertino / palette ──
-dontwarn io.github.alexzhirkevich.**
-dontwarn androidx.palette.**

# Keep app entry points and Hilt-generated entry points
-keep class com.varun.obsidian.ObsidianApplication { *; }
-keep class com.varun.obsidian.MainActivity { *; }
-keep class com.varun.obsidian.core.playback.ObsidianPlaybackService { *; }
