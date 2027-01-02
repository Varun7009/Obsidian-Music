import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.FramesComputationMode
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Properties
import java.util.zip.ZipFile

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.hilt.android)
  alias(libs.plugins.ksp)
}

// Installed locally from the authenticated Discord developer portal. Keep the
// vendor SDK isolated: the ordinary music app still builds when it is absent.
val discordSdkAar = file("libs/discord_partner_sdk.aar")

android {
    namespace = "com.varun.obsidian"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.varun.obsidian"
        minSdk = 24
        targetSdk = 35
        versionCode = 19
        versionName = "3.5.5"
        manifestPlaceholders["appAuthRedirectScheme"] = "obsidian"
        buildConfigField("boolean", "DISCORD_SDK_INCLUDED", discordSdkAar.isFile.toString())
        externalNativeBuild {
            cmake {
                arguments.add("-DOBSIDIAN_DISCORD_SDK_INCLUDED=${if (discordSdkAar.isFile) "ON" else "OFF"}")
            }
        }

        // Native FLAC codec (app/src/main/cpp) — Lossless quality tier.
        ndkVersion = "27.0.12077973"
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    // Signing credentials are read from keystore.properties in project root, parent directory,
    // or the user's home keystore (~/keystore/keystore.properties).
    val userHomeKeystore = file("${System.getProperty("user.home")}/keystore/keystore.properties")
    val keystorePropsFile = rootProject.file("keystore.properties").takeIf { it.exists() }
        ?: rootProject.file("../keystore/keystore.properties").takeIf { it.exists() }
        ?: userHomeKeystore.takeIf { it.exists() }
    val keystoreProps = Properties()
    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = false
        }
        if (keystorePropsFile != null) {
            keystorePropsFile.inputStream().use { stream -> keystoreProps.load(stream) }
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = false
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystorePropsFile != null) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
            buildConfigField("boolean", "VERBOSE_LOGGING", "false")
        }
        debug {
            if (keystorePropsFile != null) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
            // Debug-only flag used to gate verbose logging; release keeps it false by default.
            buildConfigField("boolean", "VERBOSE_LOGGING", "true")
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
      compose = true
      aidl = false
      buildConfig = true
      shaders = false
      prefab = discordSdkAar.isFile
    }

    // Native FLAC codec (Lossless quality tier) — sources under src/main/cpp.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // Bundle the official SDK's third-party license notices without exposing the vendor archive.
    if (discordSdkAar.isFile) {
        sourceSets.getByName("main").assets.srcDir("libs/discord-notices")
    }

    packaging {
      resources {
        excludes += "/META-INF/{AL2.0,LGPL2.1}"
      }
    }
}

kotlin {
    jvmToolchain(17)
}

configurations.all {
    resolutionStrategy {
        force("com.github.TeamNewPipe:nanojson:c7a6c1c08d16b6d5ecded34758e6415e07be2166")
    }
    // Only exclude protobuf from runtime configs, not from KSP/annotation processor configs
    // This prevents Hilt code generation from breaking
    val name = this.name
    val isProcessorConfig = name.contains("ksp", ignoreCase = true) ||
        name.contains("kapt", ignoreCase = true) ||
        name.contains("annotationProcessor", ignoreCase = true) ||
        name.contains("classpath", ignoreCase = true)
    if (!isProcessorConfig) {
        exclude(group = "com.google.protobuf", module = "protobuf-java")
    }
}

dependencies {
  if (discordSdkAar.isFile) {
      implementation(files(discordSdkAar))
      implementation("androidx.browser:browser:1.8.0")
  }

  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation("androidx.documentfile:documentfile:1.0.1")

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation("androidx.compose.material:material")
  implementation("androidx.compose.material:material-icons-extended")
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, Android runner
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  // Navigation
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  // Media3
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.exoplayer.hls)
  implementation(libs.androidx.media3.exoplayer.dash)
  implementation(libs.androidx.media3.session)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.datasource.okhttp)

  // Hilt
  implementation(libs.hilt.android)
  ksp(libs.hilt.compiler)
  implementation(libs.androidx.hilt.navigation.compose)

  // Room Database
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  ksp(libs.androidx.room.compiler)

  // Coil
  implementation(libs.coil.compose)

  // YouTube Music Streaming Engine (official BravePipeExtractor; pure Java 11, compatible with Kotlin 2.0.20)
  // PipePipeExtractor upstream (InfinityLoop1308) targets Java 25 bytecode and shares the org.schabi.newpipe.extractor
  // package with BravePipeExtractor, while app/src uses BravePipeExtractor's PoTokenProvider/PoTokenResult API only.
  implementation("com.github.bravepipeproject:extractor:v0.26.5-2.3.7")

  // Networking
  implementation("com.squareup.okhttp3:okhttp:4.12.0")
  implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
  implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.7.3")
  implementation("com.squareup.retrofit2:retrofit:2.9.0")
  implementation("com.squareup.retrofit2:converter-gson:2.9.0")
  implementation("androidx.work:work-runtime-ktx:2.9.0")
  implementation("androidx.startup:startup-runtime:1.1.1")
  implementation("org.json:json:20231013")
  implementation("org.jsoup:jsoup:1.18.1")
  implementation("net.openid:appauth:0.11.1")
  
  // Paging
  implementation("androidx.paging:paging-compose:3.3.0")

  // Cupertino Compose
  implementation("io.github.alexzhirkevich:cupertino:0.1.0-alpha04")
  implementation("io.github.alexzhirkevich:cupertino-adaptive:0.1.0-alpha04")
  implementation("io.github.alexzhirkevich:cupertino-icons-extended:0.1.0-alpha04")

  // Glassmorphism Blur
  implementation(libs.haze)
  implementation(libs.haze.materials)
}
dependencies {
    implementation("androidx.palette:palette-ktx:1.0.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.2")
}

abstract class UrlCodecTransformFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun createClassVisitor(
        classContext: ClassContext,
        nextClassVisitor: ClassVisitor
    ): ClassVisitor {
        return object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            override fun visitMethod(
                access: Int,
                name: String,
                descriptor: String,
                signature: String?,
                exceptions: Array<out String>?
            ): MethodVisitor {
                val mv = super.visitMethod(access, name, descriptor, signature, exceptions)
                return object : MethodVisitor(Opcodes.ASM9, mv) {
                    override fun visitMethodInsn(
                        opcode: Int,
                        owner: String,
                        methodName: String,
                        methodDescriptor: String,
                        isInterface: Boolean
                    ) {
                        if (opcode == Opcodes.INVOKESTATIC &&
                            ((owner == "java/net/URLDecoder" && methodName == "decode") ||
                                (owner == "java/net/URLEncoder" && methodName == "encode")) &&
                            methodDescriptor == "(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/lang/String;"
                        ) {
                            super.visitMethodInsn(
                                Opcodes.INVOKEVIRTUAL,
                                "java/nio/charset/Charset",
                                "name",
                                "()Ljava/lang/String;",
                                false
                            )
                            super.visitMethodInsn(
                                Opcodes.INVOKESTATIC,
                                owner,
                                methodName,
                                "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                                false
                            )
                        } else {
                            super.visitMethodInsn(opcode, owner, methodName, methodDescriptor, isInterface)
                        }
                    }
                }
            }
        }
    }

    override fun isInstrumentable(classData: ClassData): Boolean = true
}

androidComponents {
    onVariants { variant ->
        variant.instrumentation.transformClassesWith(
            UrlCodecTransformFactory::class.java,
            InstrumentationScope.ALL
        ) {}
        variant.instrumentation.setAsmFramesComputationMode(FramesComputationMode.COPY_FRAMES)
    }
}

// Verifies built APKs under app/build/outputs/apk/ contain zero API-33 (String, Charset)
// URLDecoder/URLEncoder references across every packaged DEX file.
tasks.register("verifyApkDexUrlCodec") {
    group = "verification"
    description = "Scans built debug/release APK DEX method_ids for API-33 URLDecoder/URLEncoder(String, Charset) calls."
    val apkOutputDir = layout.buildDirectory.dir("outputs/apk")
    doLast {
        val apkRoot = apkOutputDir.get().asFile
        val apks = apkRoot.walkTopDown().filter { it.isFile && it.extension == "apk" }.sortedBy { it.name }.toList()
        if (apks.isEmpty()) {
            throw GradleException("No built APKs found under ${apkRoot.absolutePath}. Run assembleDebug / assembleRelease first.")
        }

        val forbiddenTargets = setOf(
            "Ljava/net/URLDecoder;.decode(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/lang/String;",
            "Ljava/net/URLEncoder;.encode(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/lang/String;"
        )

        fun readUleb128(buf: ByteBuffer): Int {
            var result = 0
            var shift = 0
            while (true) {
                val b = buf.get().toInt() and 0xFF
                result = result or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
        }

        fun scanDex(bytes: ByteArray): List<String> {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val strCount = buf.getInt(56)
            val strOff = buf.getInt(60)
            val typeCount = buf.getInt(64)
            val typeOff = buf.getInt(68)
            val protoCount = buf.getInt(72)
            val protoOff = buf.getInt(76)
            val methodCount = buf.getInt(88)
            val methodOff = buf.getInt(92)

            val strings = Array(strCount) { i ->
                val dataOff = buf.getInt(strOff + i * 4)
                buf.position(dataOff)
                readUleb128(buf)
                val out = ByteArrayOutputStream()
                while (true) {
                    val b = buf.get().toInt() and 0xFF
                    if (b == 0) break
                    out.write(b)
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
            val types = Array(typeCount) { i -> strings[buf.getInt(typeOff + i * 4)] }
            val protos = Array(protoCount) { i ->
                val base = protoOff + i * 12
                val ret = types[buf.getInt(base + 4)]
                val paramsOff = buf.getInt(base + 8)
                val params = if (paramsOff == 0) "" else buildString {
                    val pCount = buf.getInt(paramsOff)
                    for (p in 0 until pCount) {
                        append(types[buf.getShort(paramsOff + 4 + p * 2).toInt() and 0xFFFF])
                    }
                }
                "($params)$ret"
            }

            val hits = mutableListOf<String>()
            for (i in 0 until methodCount) {
                val base = methodOff + i * 8
                val classIdx = buf.getShort(base).toInt() and 0xFFFF
                val protoIdx = buf.getShort(base + 2).toInt() and 0xFFFF
                val nameIdx = buf.getInt(base + 4)
                val sig = "${types[classIdx]}.${strings[nameIdx]}${protos[protoIdx]}"
                if (sig in forbiddenTargets) hits += sig
            }
            return hits
        }

        for (apk in apks) {
            var dexCount = 0
            val violations = mutableListOf<String>()
            ZipFile(apk).use { zip ->
                val entries = zip.entries().asSequence()
                    .filter { it.name.startsWith("classes") && it.name.endsWith(".dex") }
                    .sortedBy { it.name }
                    .toList()
                for (entry in entries) {
                    dexCount++
                    val hits = zip.getInputStream(entry).use { scanDex(it.readBytes()) }
                    hits.forEach { violations += "${entry.name}: $it" }
                }
            }
            if (dexCount == 0) {
                throw GradleException("APK ${apk.name} contained 0 DEX files.")
            }
            if (violations.isNotEmpty()) {
                throw GradleException("Found API-33 URL codec calls in ${apk.name}: ${violations.joinToString()}")
            }
            logger.lifecycle("verifyApkDexUrlCodec: ${apk.name} ($dexCount DEX files) -> 0 API-33 URLDecoder/URLEncoder(String, Charset) calls.")
        }
    }
}
