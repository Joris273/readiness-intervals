import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.readiness.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.readiness.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 16
        versionName = "4.4"
        vectorDrawables { useSupportLibrary = true }
    }

    /* Signatur: Der Schlüssel liegt NICHT im Repository.
       `local.properties` (per .gitignore ausgeschlossen) verweist mit
       `readiness.signing.file=<Pfad>\signing.properties` auf eine Datei außerhalb des Repos,
       in der CI übernimmt das die Umgebungsvariable READINESS_SIGNING_FILE. Die Datei enthält
       readiness.keystore, readiness.keystore.password, readiness.key.alias und
       readiness.key.password. Fehlt sie, wird mit dem Standard-Debug-Schlüssel des Rechners
       signiert — eine so gebaute APK lässt sich dann nicht über eine anders signierte
       installieren (Android verlangt erst die Deinstallation, dabei gehen API-Key,
       Einstellungen und Kraftdaten-Cache verloren). */
    val localProps = Properties().apply {
        rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }
    val signingProps = Properties().apply {
        (localProps.getProperty("readiness.signing.file") ?: System.getenv("READINESS_SIGNING_FILE"))
            ?.let { File(it) }?.takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }
    signingConfigs {
        if (signingProps.getProperty("readiness.keystore") != null) {
            create("shared") {
                storeFile = File(signingProps.getProperty("readiness.keystore"))
                storePassword = signingProps.getProperty("readiness.keystore.password")
                keyAlias = signingProps.getProperty("readiness.key.alias")
                keyPassword = signingProps.getProperty("readiness.key.password")
            }
        }
    }
    val appSigning = signingConfigs.findByName("shared") ?: signingConfigs.getByName("debug")
    /* In der CI bekommt der DEBUG-Build nie den Release-Schlüssel: eine debugfähige, produktiv
       signierte APK als herunterladbares Artefakt ließe sich über die echte App installieren
       und gäbe mit ADB-Zugang deren Daten per `run-as` frei. Lokal bleibt es beim gemeinsamen
       Schlüssel, damit ein Debug-Build die installierte App ohne Datenverlust ersetzt. */
    val debugSigning = if (System.getenv("CI") == "true") signingConfigs.getByName("debug") else appSigning

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = debugSigning
        }
        release {
            /* R8 an: kotlinx.serialization, WorkManager, Glance und OkHttp bringen ihre Regeln
               selbst mit, die eigenen Ergänzungen stehen in proguard-rules.pro. Ein Fehler hier
               zeigt sich erst zur LAUFZEIT — deshalb vor jedem Release den Probe-Build
               „canary" (unten) auf einem Gerät starten. */
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Ohne signing.properties fehlt der Schlüssel: dann entsteht eine UNSIGNIERTE Release-APK
            signingConfig = signingConfigs.findByName("shared")
        }
        /* Demo: synthetische Daten statt intervals.icu, eigene Kennung. Installiert sich neben
           der echten App, ohne deren Daten zu berühren — für Screenshots und zum Ausprobieren
           ohne API-Key. */
        create("demo") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".demo"
            versionNameSuffix = "-demo"
            matchingFallbacks += "debug"
        }
        /* Probe-Build: derselbe R8-Lauf wie beim Release, aber mit eigener Kennung und
           Demo-Daten. Installiert sich NEBEN der echten App. Bricht R8 etwas, das erst zur
           Laufzeit auffällt (vor allem die verschlüsselten Einstellungen), dann hier — und
           nicht in der App, in der der API-Key liegt. */
        create("canary") {
            initWith(getByName("release"))
            applicationIdSuffix = ".canary"
            versionNameSuffix = "-canary"
            signingConfig = appSigning
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Kotlin-JVM-Ziel folgt mit eingebautem Kotlin (AGP 9) automatisch compileOptions.targetCompatibility
    buildFeatures { compose = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    // nur -core: gebraucht werden zwei Symbole, -extended brächte mehrere tausend in die APK
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")

    testImplementation("junit:junit:4.13.2")
}
