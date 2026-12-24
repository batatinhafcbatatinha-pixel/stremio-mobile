import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.batatinha.stremio"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.batatinha.stremio"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "0.4.0"
    }

    // One APK per architecture, so a device downloads only its own libraries
    // (mpv and FFmpeg are most of the size).
    splits {
        abi {
            isEnable = true
            reset()
            // One device only, faster and smaller: -Pabi=arm64-v8a
            include(*((findProperty("abi") as String?)?.split(",") ?: listOf("arm64-v8a", "x86_64")).toTypedArray())
            isUniversalApk = false
        }
    }

    // CI signs with the key in its secrets; a local build signs with the debug key.
    val keystore = System.getenv("ANDROID_KEYSTORE")?.let(::file)?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) {
            create("ci") {
                storeFile = keystore
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("ci") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = false
        compose = true
    }
    packaging {
        // Compressed: libnode.so (the phone's streaming server) is 49 MB raw
        // and 15 MB compressed. Android extracts them once, at install.
        jniLibs.useLegacyPackaging = true
        resources.excludes += listOf("META-INF/**", "kotlin/**", "**.kotlin_builtins", "DebugProbesKt.bin")
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Builds the Rust core (../../core) into jniLibs with cargo-ndk.
// Skip with -PskipRust when the libraries are already built.
val cargoBuild = tasks.register<Exec>("cargoBuild") {
    group = "build"
    description = "Builds libstremio_mobile.so for every ABI with cargo-ndk"
    workingDir = rootProject.file("../core")
    // Prefer rustup's toolchain (it has the Android targets) over another Rust on the PATH.
    val rustupBin = File(System.getProperty("user.home"), ".cargo/bin")
    val rustupCargo = listOf("cargo.exe", "cargo").map { File(rustupBin, it) }.firstOrNull { it.isFile }
    if (rustupCargo != null) {
        environment("PATH", rustupBin.absolutePath + File.pathSeparator + System.getenv("PATH"))
    }
    commandLine(
        rustupCargo?.absolutePath ?: "cargo", "ndk",
        "-t", "arm64-v8a", "-t", "x86_64",
        "-P", "26",
        "-o", project.file("src/main/jniLibs").absolutePath,
        "build", "--release", "--features", "app",
    )
}

// The streaming server on the phone (core/src/node.rs): Node.js for Android
// from nodejs-mobile and Stremio's server.js, the same one the desktop app
// runs. Both are downloaded at build time (not in the repository) and checked
// against their SHA-256.
val nodeMobileVersion = "18.20.4"
val nodeMobileSha256 = "bd7321eaa1a7602fbe0bb87302df2d79d87835cf4363fbdd17c350dbb485c2af"
val serverJsVersion = "4.24.0"
val serverJsSha256 = "431c914f621ce945dfd5384232cb85705f27e53e7ad931c2e18a967dfcdae52b"
val downloads = layout.buildDirectory.dir("downloads")
val nodeJniLibs = layout.buildDirectory.dir("generated/nodeJniLibs")
val serverAssets = layout.buildDirectory.dir("generated/serverAssets")

fun download(url: String, target: File, sha256: String) {
    fun hash(file: File) = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    if (target.isFile && hash(target) == sha256) return
    target.parentFile.mkdirs()
    URI(url).toURL().openStream().use { input -> target.outputStream().use { input.copyTo(it) } }
    val actual = hash(target)
    if (actual != sha256) {
        target.delete()
        throw GradleException("$url: SHA-256 $actual, expected $sha256")
    }
}

val nodeMobile = tasks.register("nodeMobile") {
    group = "build"
    description = "Downloads libnode.so (nodejs-mobile) for every ABI"
    val out = nodeJniLibs
    outputs.dir(out)
    inputs.property("version", nodeMobileVersion)
    doLast {
        val zip = downloads.get().file("nodejs-mobile-v$nodeMobileVersion-android.zip").asFile
        download(
            "https://github.com/nodejs-mobile/nodejs-mobile/releases/download/v$nodeMobileVersion/nodejs-mobile-v$nodeMobileVersion-android.zip",
            zip, nodeMobileSha256,
        )
        val target = out.get().asFile
        target.deleteRecursively()
        ZipFile(zip).use { archive ->
            for (abi in listOf("arm64-v8a", "x86_64")) {
                val entry = archive.getEntry("bin/$abi/libnode.so") ?: throw GradleException("no libnode.so for $abi")
                val file = File(target, "$abi/libnode.so")
                file.parentFile.mkdirs()
                archive.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
            }
        }
    }
}

val serverJs = tasks.register("serverJs") {
    group = "build"
    description = "Downloads Stremio's server.js and adds the bootstrap"
    val out = serverAssets
    val bootstrap = project.file("src/streaming-server/bootstrap.js")
    val tuning = project.file("src/streaming-server/server-tuning.js")
    inputs.file(bootstrap)
    inputs.file(tuning)
    // Extras of whoever builds it (local/index.js, not in the repository), run by the bootstrap.
    val extras = rootProject.file("../local/index.js")
    inputs.files(extras)
    inputs.property("version", serverJsVersion)
    outputs.dir(out)
    doLast {
        val target = out.get().dir("streaming-server").asFile
        target.mkdirs()
        val cached = downloads.get().file("server-$serverJsVersion.js").asFile
        download("https://dl.strem.io/server/v$serverJsVersion/desktop/server.js", cached, serverJsSha256)
        cached.copyTo(File(target, "server.js"), overwrite = true)
        bootstrap.copyTo(File(target, "bootstrap.js"), overwrite = true)
        tuning.copyTo(File(target, "server-tuning.js"), overwrite = true)
        if (extras.isFile) extras.copyTo(File(target, "local.js"), overwrite = true) else File(target, "local.js").delete()
    }
}

android.sourceSets.getByName("main") {
    jniLibs.srcDir(nodeJniLibs.get().asFile)
    assets.srcDir(serverAssets.get().asFile)
}

tasks.named("preBuild") {
    dependsOn(nodeMobile, serverJs)
    if (!project.hasProperty("skipRust")) dependsOn(cargoBuild)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    // Precompiled hot paths (scrolling, first frame) at install: smoother from the first run.
    implementation("androidx.profileinstaller:profileinstaller:1.4.0")
    // Posters: memory + disk cache, downsampled to the size drawn.
    implementation("io.coil-kt:coil-compose:2.7.0")

    // libmpv + FFmpeg for Android (the mpv-android build used by Findroid).
    implementation("dev.jdtech.mpv:libmpv:0.4.1")

    // X-Ray: who is on screen when paused. Faces found by ML Kit (offline model in the APK),
    // matched to the cast photos by MobileFaceNet (Qualcomm AI Hub, Apache-2.0) on LiteRT.
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.google.ai.edge.litert:litert:1.4.2")

    // Watch party: WebSocket to the companion service on the PC.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
