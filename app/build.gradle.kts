plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ampiptv.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ampiptv.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 11
        versionName = "1.2.8"
    }

    // APK-uri separate pe arhitectură: mai mici la descărcare pe Fire TV
    // (arm / arm64) și în emulatorul Android Studio (x86_64).
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = false
        }
    }

    // Semnare stabilă de distribuție: keystore-ul vine din secretele GitHub
    // (AMPIPTV_KEYSTORE_BASE64 etc.), decodat de workflow în fișier temporar.
    // Aceeași cheie la fiecare build => update-urile se instalează direct,
    // fără conflict de semnătură și fără dezinstalare. Fără variabilele de
    // mediu (build local), cade pe cheia debug.
    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("AMPIPTV_KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storeType = "PKCS12"
                storePassword = System.getenv("AMPIPTV_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("AMPIPTV_KEY_ALIAS") ?: "ampiptv"
                keyPassword = System.getenv("AMPIPTV_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (System.getenv("AMPIPTV_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfigs.getByName("debug")
            } else {
                signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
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
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
}
