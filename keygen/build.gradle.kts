plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.jing.jdriver.keygen"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.jing.jdriver.keygen"
        minSdk = 26
        targetSdk = 34
        versionCode = 100
        versionName = "1.0.0-ADMIN"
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.cardview:cardview:1.0.0")
}
