plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.saned.assistant"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.jing.sanedhook"
        minSdk = 26
        targetSdk = 34
        versionCode = 311
        versionName = "3.1.1-PRO"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.10"
    }

    signingConfigs {
        create("officialRelease") {
            val ksPath = System.getenv("JDRIVER_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
            val ksPass = System.getenv("JDRIVER_STORE_PASSWORD")?.takeIf { it.isNotBlank() }
            val kAlias = System.getenv("JDRIVER_KEY_ALIAS")?.takeIf { it.isNotBlank() }
            val kPass = System.getenv("JDRIVER_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
            if (ksPath != null && ksPass != null && kAlias != null && kPass != null) {
                storeFile = file(ksPath)
                storePassword = ksPass
                keyAlias = kAlias
                keyPassword = kPass
            }
        }
    }

    flavorDimensions += "mode"
    productFlavors {
        create("clean") {
            dimension = "mode"
            buildConfigField("boolean", "ENABLE_LOG_SPY", "false")
        }
        create("diag") {
            dimension = "mode"
            versionNameSuffix = "-DIAG"
            buildConfigField("boolean", "ENABLE_LOG_SPY", "true")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("officialRelease").takeIf { it.storeFile != null }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("officialRelease").takeIf { it.storeFile != null }
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        getByName("main") {
            resources.srcDirs("src/main/resources")
            assets.srcDirs("src/main/assets")
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            merges += "META-INF/xposed/**"
            pickFirsts += "META-INF/xposed/**"
            excludes += setOf(
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "META-INF/*.version",
                "META-INF/com/android/build/**",
                "META-INF/{AL2.0,LGPL2.1}"
            )
        }
    }
}

// Incremental native build for app/src/main/cpp/jdriver_sec.cpp -> jniLibs/<abi>/libjdriver_sec.so
// Uses Amice OLLVM NDK wrapper when AMICE_NDK_DIR is configured (e.g. GitHub Actions CI),
// with automatic fallback to standard Android NDK clang++ for local builds.
val compileNativeSecurity by tasks.registering {
    group = "build"
    description = "Compiles native C++ security library (libjdriver_sec.so) with OLLVM or NDK clang++"
    val cppFile = file("src/main/cpp/jdriver_sec.cpp")
    val amiceNdkDir = System.getenv("AMICE_NDK_DIR")?.takeIf { it.isNotBlank() }
    val amiceWrapper = amiceNdkDir?.let { file("$it/amice/bin/amice-clang++") }?.takeIf { it.exists() }
    val ollvmActive = amiceWrapper != null && (System.getenv("AMICE_OLLVM_ENABLE") ?: "true").equals("true", ignoreCase = true)

    inputs.file(cppFile)
    inputs.property("ollvmActive", ollvmActive)
    outputs.dir(file("src/main/jniLibs"))

    doLast {
        if (!cppFile.exists()) {
            throw GradleException("Missing native source: ${cppFile.absolutePath}")
        }

        if (ollvmActive && amiceWrapper != null) {
            val amiceTargets = listOf(
                "arm64-v8a" to "aarch64-linux-android26",
                "armeabi-v7a" to "armv7a-linux-androideabi26",
                "x86_64" to "x86_64-linux-android26"
            )
            for ((abi, targetTriple) in amiceTargets) {
                val outDir = file("src/main/jniLibs/$abi")
                outDir.mkdirs()
                val outSo = file("${outDir.absolutePath}/libjdriver_sec.so")
                project.exec {
                    commandLine(
                        amiceWrapper.absolutePath,
                        "--target=$targetTriple",
                        "-shared", "-fPIC", "-O3", "-fstack-protector-strong", "-D_FORTIFY_SOURCE=2",
                        "-fvisibility=hidden", "-fvisibility-inlines-hidden",
                        "-ffunction-sections", "-fdata-sections",
                        "-fno-exceptions", "-fno-rtti", "-nostdlib++",
                        "-Wl,--gc-sections", "-Wl,--strip-all", "-Wl,--exclude-libs,ALL", "-Wl,-z,relro,-z,now",
                        "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384",
                        cppFile.absolutePath, "-o", outSo.absolutePath
                    )
                }
                println("[Native-OLLVM] Compiled ${outSo.relativeTo(projectDir)} (${outSo.length()} bytes)")
            }
            return@doLast
        }

        val sdkRoot = System.getenv("ANDROID_HOME")
            ?: System.getenv("ANDROID_SDK_ROOT")
            ?: "/usr/local/lib/android/sdk"
        val ndkDir = file("$sdkRoot/ndk")
        val prebuiltDir = ndkDir.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedBy { it.name }
            ?.lastOrNull()
            ?.let { latestNdk ->
                listOf("linux-x86_64", "darwin-x86_64", "windows-x86_64")
                    .map { host -> file("${latestNdk.absolutePath}/toolchains/llvm/prebuilt/$host/bin") }
                    .firstOrNull { it.exists() }
            }

        if (prebuiltDir == null) {
            throw GradleException("Android NDK clang++ toolchain not found under $sdkRoot/ndk")
        }

        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val ext = if (isWin) ".cmd" else ""
        val targets = listOf(
            "arm64-v8a" to "aarch64-linux-android26-clang++$ext",
            "armeabi-v7a" to "armv7a-linux-androideabi26-clang++$ext",
            "x86_64" to "x86_64-linux-android26-clang++$ext"
        )

        for ((abi, compilerName) in targets) {
            val compiler = file("${prebuiltDir.absolutePath}/$compilerName")
            if (!compiler.exists()) continue
            val outDir = file("src/main/jniLibs/$abi")
            outDir.mkdirs()
            val outSo = file("${outDir.absolutePath}/libjdriver_sec.so")
            if (outSo.exists() && outSo.lastModified() >= cppFile.lastModified()) {
                continue
            }
            project.exec {
                commandLine(
                    compiler.absolutePath,
                    "-shared", "-fPIC", "-O3", "-fstack-protector-strong", "-D_FORTIFY_SOURCE=2",
                    "-fvisibility=hidden", "-fvisibility-inlines-hidden",
                    "-ffunction-sections", "-fdata-sections",
                    "-fno-exceptions", "-fno-rtti", "-nostdlib++",
                    "-Wl,--gc-sections", "-Wl,--strip-all", "-Wl,--exclude-libs,ALL", "-Wl,-z,relro,-z,now",
                    "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384",
                    cppFile.absolutePath, "-o", outSo.absolutePath
                )
            }
            println("[Native] Compiled ${outSo.relativeTo(projectDir)} (${outSo.length()} bytes)")
        }
    }
}

tasks.named("preBuild") {
    dependsOn(compileNativeSecurity)
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")

    // Jetpack Compose Material 3
    implementation(platform("androidx.compose:compose-bom:2024.02.02"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.8.2")

    // LibXposed official API from Maven Central (version 102.0.0)
    compileOnly("io.github.libxposed:api:102.0.0")
}
