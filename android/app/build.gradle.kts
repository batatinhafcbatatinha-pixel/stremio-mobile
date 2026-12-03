plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.batatinha.stremio"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.batatinha.stremio"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
    }

    // One APK per architecture, so a device downloads only its own libraries
    // (mpv and FFmpeg are most of the size).
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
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
    }
    packaging {
        jniLibs.useLegacyPackaging = false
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
        "build", "--release",
    )
}

// The Web UI: a build of the stremio-web fork (pnpm run build), copied into
// the APK's assets. -PwebBuild=<folder> to use another one.
val webBuild = providers.gradleProperty("webBuild").orElse(rootProject.file("../../stremio-web/build").absolutePath)
val copyWebUi = tasks.register<Sync>("copyWebUi") {
    group = "build"
    description = "Copies the stremio-web build into the assets"
    from(webBuild) {
        exclude("**/*.map")
    }
    into(project.file("src/main/assets/web"))
    doFirst {
        if (!File(webBuild.get(), "index.html").isFile) {
            throw GradleException("No Web UI build in ${webBuild.get()} (run 'pnpm run build' in stremio-web)")
        }
    }
}

tasks.named("preBuild") {
    dependsOn(copyWebUi)
    if (!project.hasProperty("skipRust")) dependsOn(cargoBuild)
}

dependencies {
    // libmpv + FFmpeg for Android (the mpv-android build used by Findroid).
    implementation("dev.jdtech.mpv:libmpv:0.4.1")
}
