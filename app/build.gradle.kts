plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}


// Normalizează un secret citit din mediu: fără spații la capete, fără
// prefixul "NUME=" dacă a fost copiată toată linia, fără ghilimele.
fun secretEnv(name: String): String? {
    var v = System.getenv(name)?.trim() ?: return null
    if (v.startsWith("$name=")) v = v.removePrefix("$name=").trim()
    if (v.length >= 2 && v.first() == '"' && v.last() == '"') v = v.substring(1, v.length - 1).trim()
    return v.takeIf { it.isNotBlank() }
}

// Parola cheii de semnare: prin design e aceeași valoare ca parola
// keystore-ului (generată o singură dată), deci o citim din
// AMPIPTV_KEYSTORE_PASSWORD, verificată deja de diagnosticul din workflow.
// Astfel build-ul nu mai depinde de secretul separat AMPIPTV_KEY_PASSWORD,
// care poate ajunge diferit la copiere; rămâne doar ca fallback.
fun signingKeyPassword(): String? =
    secretEnv("AMPIPTV_KEYSTORE_PASSWORD") ?: secretEnv("AMPIPTV_KEY_PASSWORD")

// Diagnostic CI: dacă build-ul pică, publică eroarea ca adnotare GitHub
// (::error::), vizibilă prin API fără acces la loguri. Fără secrete: doar
// mesajele excepțiilor, trunchiate.
gradle.buildFinished {
    val failure = this.failure
    if (failure != null && System.getenv("CI") == "true") {
        val chain = generateSequence(failure as Throwable?) { it.cause }
            .mapNotNull { it.message?.replace(Regex("\\s+"), " ")?.trim() }
            .filter { it.isNotEmpty() }
            .take(4)
            .joinToString(" <- ")
            .take(900)
        println("::error title=AMPIPTV build failure::$chain")
    }
}

android {
    namespace = "com.ampiptv.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ampiptv.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 20
        versionName = "1.4.0"
    }

    buildFeatures {
        buildConfig = true
    }

    // Fără baseline profile în APK: pe firmware-uri vechi (Thomson
    // Android TV 9 / UnionTV) dexopt-ul la instalare cu profil generat
    // de toolchain-ul nou poate eșua silențios după INSTALAȚI.
    // Profilul e doar optimizare de pornire, nu funcționalitate.
    packaging {
        resources {
            excludes += setOf(
                "/assets/dexopt/baseline.prof",
                "/assets/dexopt/baseline.profm",
                "assets/dexopt/baseline.prof",
                "assets/dexopt/baseline.profm",
                "**/dexopt/baseline.prof",
                "**/dexopt/baseline.profm"
            )
        }
    }

    // O SINGURĂ aplicație pentru Android 9 (API 28) în sus: ambele
    // flavor-uri (păstrate doar pentru workflow-ul existent) produc
    // același APK unic AMPIPTV-universal.apk, cu configurația dovedită
    // pe Thomson Android TV 9 / UnionTV: targetSdk 29, manifest curățat
    // (src/standard = src/legacy), semnare v1+v2 stabilă. Merge pe
    // Thomson, Fire TV, Android modern și emulator. compileSdk rămâne
    // 35 pentru că bibliotecile AndroidX/Media3 cer platformă nouă.
    flavorDimensions += "device"
    productFlavors {
        create("standard") {
            dimension = "device"
            targetSdk = 29
            buildConfigField(
                "String",
                "UPDATE_APK_FILE_NAME",
                "\"AMPIPTV-universal.apk\""
            )
        }
        create("legacy") {
            dimension = "device"
            targetSdk = 29
            buildConfigField(
                "String",
                "UPDATE_APK_FILE_NAME",
                "\"AMPIPTV-universal.apk\""
            )
        }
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
            ?.let { "$it/ampiptv-release.jks" },
        // Workflow-ul decodează keystore-ul lângă workspace, înainte de
        // invocarea Gradle pentru assembleRelease.
        "../ampiptv-release.jks"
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
            " storePassword=" + if (secretEnv("AMPIPTV_KEYSTORE_PASSWORD").isNullOrBlank()) "LIPSA" else "prezent" +
            " keyAlias=" + if (System.getenv("AMPIPTV_KEY_ALIAS").isNullOrBlank()) "LIPSA" else "prezent" +
            " keyPassword=" + if (signingKeyPassword().isNullOrBlank()) "LIPSA" else "prezent (din parola keystore)")
        if (System.getenv("CI") == "true" &&
            allTasks.any { it.name in listOf("assembleRelease", "packageRelease", "bundleRelease") }) {
            val missing = listOf(
                "AMPIPTV_KEYSTORE_PASSWORD", "AMPIPTV_KEY_ALIAS"
            ).filter { secretEnv(it) == null }
            if (missing.isNotEmpty()) {
                throw GradleException(
                    "Secrete GitHub lipsa pentru semnarea stabila: " +
                        missing.joinToString(", "))
            }
        }

        // NU setăm storeFile aici: la taskGraph.whenReady e prea târziu
        // ("It is too late to set storeFilePath"), AGP a citit deja
        // signingConfig-ul. Configurarea se face la evaluare, mai jos în
        // signingConfigs.create("release"), unde keystore-ul decodat de
        // workflow există deja la invocarea assembleRelease.
        if (ks == null && System.getenv("CI") == "true" &&
            allTasks.any { it.name in listOf("assembleRelease", "packageRelease", "bundleRelease") }) {
            throw GradleException(
                "Keystore-ul stabil de release lipseste in CI; refuz semnarea debug")
        }
    }

    signingConfigs {
        create("release") {
            // Compatibilitate instalatori vechi (Thomson Android TV 9 /
            // UnionTV): fără semnătură v1 (JAR), instalatorul dă
            // „problemă la analizarea pachetului” deși minSdk e acoperit.
            // AGP dezactivează v1 implicit când minSdk >= 24, deci îl
            // forțăm explicit, împreună cu v2; v3/v4 rămân oprite pentru
            // compatibilitate maximă (Fire TV acceptă v1+v2 fără probleme).
            enableV1Signing = true
            enableV2Signing = true
            if (releaseKeystore != null) {
                storeFile = releaseKeystore
                storeType = "PKCS12"
                storePassword = secretEnv("AMPIPTV_KEYSTORE_PASSWORD")
                keyAlias = "ampiptv"
                keyPassword = signingKeyPassword()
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



// Workflow-ul existent (pe care nu-l putem edita din conector) caută
// APK-urile în app/build/outputs/apk/release/*.apk. Cu flavor-uri, AGP le
// pune în apk/standard/release și apk/legacy/release, deci după
// assembleRelease le copiem în folderul așteptat de workflow. APK-ul
// legacy universal primește numele clar AMPIPTV-legacy.apk (fără
// „universal”, ca pasul de redenumire din workflow să nu-l suprascrie
// peste AMPIPTV-universal.apk); split-urile legacy primesc nume proprii.
tasks.matching { it.name == "assembleRelease" }.configureEach {
    doLast {
        project.copy {
            from("build/outputs/apk/standard/release") {
                include("*.apk")
            }
            from("build/outputs/apk/legacy/release") {
                include("*.apk")
                rename { name ->
                    when {
                        name.contains("universal") -> "AMPIPTV-legacy.apk"
                        name.contains("arm64-v8a") -> "AMPIPTV-legacy-arm64.apk"
                        name.contains("armeabi-v7a") -> "AMPIPTV-legacy-arm.apk"
                        name.contains("x86_64") -> "AMPIPTV-legacy-x86_64.apk"
                        name.contains("x86") -> "AMPIPTV-legacy-x86.apk"
                        else -> name
                    }
                }
            }
            into("build/outputs/apk/release")
        }
    }
}

// Workflow-ul rulează `gradle testDebugUnitTest`; cu flavor-uri numele e
// ambiguu (testStandardDebugUnitTest / testLegacyDebugUnitTest), deci
// creăm task-ul agregat exact cu numele așteptat de workflow.
afterEvaluate {
    if (tasks.findByName("testDebugUnitTest") == null) {
        tasks.register("testDebugUnitTest") {
            group = "verification"
            description = "Rulează testele unitare debug pentru toate variantele."
            dependsOn(
                "testStandardDebugUnitTest",
                "testLegacyDebugUnitTest"
            )
        }
    }
}
