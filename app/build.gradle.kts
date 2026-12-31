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

    // ATENȚIE: workflow-ul rulează testele Gradle ÎNAINTE de decodarea
    // keystore-ului, deci la configurare fișierul poate lipsi încă.
    // Recitim calea la execuția task-urilor (după decodare) și abia atunci
    // completăm signingConfig-ul release; în CI, lipsa lui oprește build-ul
    // ca să nu publicăm din greșeală o semnătură debug temporară.
    gradle.taskGraph.whenReady {
        val ks = listOfNotNull(
            System.getenv("AMPIPTV_KEYSTORE_PATH")?.takeIf { it.isNotBlank() },
            System.getenv("RUNNER_TEMP")?.takeIf { it.isNotBlank() }
                ?.let { "$it/ampiptv-release.jks" }
        ).map { file(it) }.firstOrNull { it.exists() }
        println("AMPIPTV signing (taskGraph): keystore=" + (ks?.absolutePath ?: "LIPSA") +
            " storePassword=" + if (System.getenv("AMPIPTV_KEYSTORE_PASSWORD")?.trim().isNullOrBlank()) "LIPSA" else "prezent" +
            " keyAlias=" + if (System.getenv("AMPIPTV_KEY_ALIAS").isNullOrBlank()) "LIPSA" else "prezent" +
            " keyPassword=" + if (System.getenv("AMPIPTV_KEY_PASSWORD")?.trim().isNullOrBlank()) "LIPSA" else "prezent")
        if (System.getenv("CI") == "true" &&
            allTasks.any { it.name in listOf("assembleRelease", "packageRelease", "bundleRelease") }) {
            val missing = listOf(
                "AMPIPTV_KEYSTORE_PASSWORD", "AMPIPTV_KEY_ALIAS", "AMPIPTV_KEY_PASSWORD"
            ).filter { System.getenv(it).isNullOrBlank() }
            if (missing.isNotEmpty()) {
                throw GradleException(
                    "Secrete GitHub lipsa pentru semnarea stabila: " +
                        missing.joinToString(", "))
            }
        }

        // Diagnostic semnare: numeste exact secretul gresit, prin adnotare
        // GitHub Actions (::error::), fara a expune vreo valoare.
        if (ks != null && System.getenv("CI") == "true" &&
            allTasks.any { it.name in listOf("assembleRelease", "packageRelease", "bundleRelease") }) {
            val storePass = System.getenv("AMPIPTV_KEYSTORE_PASSWORD")?.trim()
            val alias = System.getenv("AMPIPTV_KEY_ALIAS")?.trim()
            val keyPass = System.getenv("AMPIPTV_KEY_PASSWORD")?.trim()
            val keyStore = java.security.KeyStore.getInstance("PKCS12")
            try {
                ks.inputStream().use { keyStore.load(it, storePass?.toCharArray()) }
            } catch (e: Exception) {
                println("::error title=AMPIPTV secret gresit::AMPIPTV_KEYSTORE_PASSWORD nu deschide keystore-ul (sau AMPIPTV_KEYSTORE_BASE64 e corupt)")
                throw GradleException("AMPIPTV_KEYSTORE_PASSWORD gresit")
            }
            if (alias.isNullOrBlank() || !keyStore.containsAlias(alias)) {
                println("::error title=AMPIPTV secret gresit::AMPIPTV_KEY_ALIAS nu exista in keystore")
                throw GradleException("AMPIPTV_KEY_ALIAS gresit")
            }
            try {
                keyStore.getKey(alias, keyPass?.toCharArray())
                    ?: throw Exception("cheie lipsa")
            } catch (e: Exception) {
                println("::error title=AMPIPTV secret gresit::AMPIPTV_KEY_PASSWORD nu deschide cheia")
                throw GradleException("AMPIPTV_KEY_PASSWORD gresit")
            }
            println("AMPIPTV signing: toate secretele verificate OK")
        }

        if (ks != null) {
            signingConfigs.getByName("release").apply {
                storeFile = ks
                storeType = "PKCS12"
                storePassword = System.getenv("AMPIPTV_KEYSTORE_PASSWORD")?.trim()
                keyAlias = System.getenv("AMPIPTV_KEY_ALIAS")?.trim()?.takeIf { it.isNotBlank() } ?: "ampiptv"
                keyPassword = System.getenv("AMPIPTV_KEY_PASSWORD")?.trim()
            }
            buildTypes.getByName("release").signingConfig =
                signingConfigs.getByName("release")
        } else if (System.getenv("CI") == "true" &&
            allTasks.any { it.name in listOf("assembleRelease", "packageRelease", "bundleRelease") }) {
            throw GradleException(
                "Keystore-ul stabil de release lipseste in CI; refuz semnarea debug")
        }
    }

    signingConfigs {
        create("release") {
            if (releaseKeystore != null) {
                storeFile = releaseKeystore
                storeType = "PKCS12"
                storePassword = System.getenv("AMPIPTV_KEYSTORE_PASSWORD")?.trim()
                keyAlias = System.getenv("AMPIPTV_KEY_ALIAS")?.trim()?.takeIf { it.isNotBlank() } ?: "ampiptv"
                keyPassword = System.getenv("AMPIPTV_KEY_PASSWORD")?.trim()
            }
        }
    }

    buildTypes {
        release {
            // Mereu obiectul release: câmpurile lui se completează în
            // taskGraph.whenReady, după decodarea keystore-ului în CI.
            signingConfig = signingConfigs.getByName("release")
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
