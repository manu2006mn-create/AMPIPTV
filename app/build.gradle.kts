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
    // Workflow-ul decodează keystore-ul în $RUNNER_TEMP/ampiptv-release.jks.
    // ${{ runner.temp }} nu e disponibil în env: din workflow, deci calea
    // din AMPIPTV_KEYSTORE_PATH poate ajunge goală; căutăm și în RUNNER_TEMP.
    val releaseKeystore: java.io.File? = listOfNotNull(
        System.getenv("AMPIPTV_KEYSTORE_PATH")?.takeIf { it.isNotBlank() },
        System.getenv("RUNNER_TEMP")?.takeIf { it.isNotBlank() }
            ?.let { "$it/ampiptv-release.jks" }
    ).map { file(it) }.firstOrNull { it.exists() }

    println("AMPIPTV signing: keystore=" + (releaseKeystore?.absolutePath ?: "LIPSA") +
        " envPath=" + (System.getenv("AMPIPTV_KEYSTORE_PATH") ?: "null") +
        " runnerTemp=" + (System.getenv("RUNNER_TEMP") ?: "null") +
        " ci=" + (System.getenv("CI") ?: "null"))
    if (System.getenv("CI") == "true" && releaseKeystore == null) {
        throw GradleException("Keystore-ul stabil de release lipseste in CI; refuz semnarea debug")
    }

    signingConfigs {
        create("release") {
            if (releaseKeystore != null) {
                storeFile = releaseKeystore
                storeType = "PKCS12"
                storePassword = System.getenv("AMPIPTV_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("AMPIPTV_KEY_ALIAS") ?: "ampiptv"
                keyPassword = System.getenv("AMPIPTV_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (releaseKeystore == null) {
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
