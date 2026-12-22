import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.services)
}

// Signing material lives in ALTOMEDIA/. Without keystore.properties the release build
// falls back to the debug key so a fresh checkout still produces an installable APK.
val keystorePropsFile = rootProject.file("ALTOMEDIA/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

// The OTA workflow bumps version.properties before every release build, so a published APK is
// always newer than the one already installed. Reading it through providers keeps the
// configuration cache honest when the file changes.
val versionText = providers.fileContents(rootProject.layout.projectDirectory.file("version.properties"))
    .asText.getOrElse("")
val versionProps = Properties().apply { if (versionText.isNotBlank()) load(versionText.reader()) }

android {
    namespace = "com.altomedia.adon"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.altomedia.adon"
        minSdk = 24
        targetSdk = 37
        versionCode = versionProps.getProperty("versionCode")?.toIntOrNull() ?: 38
        versionName = versionProps.getProperty("versionName") ?: "1.9.0"
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
            signingConfig = if (keystorePropsFile.exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
    lint {
        // firebase-auth 25 needs Kotlin 2.4 metadata and play-services-auth 22 dropped the classic
        // GoogleSignIn API, so both upgrades are blocked until the auth code moves to Credential
        // Manager. Keeping the check off avoids a permanent false alarm.
        disable += "GradleDependency"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.play.services.auth)
    implementation(libs.firebase.database)
    implementation(libs.firebase.storage)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.play.services.location)
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.video)

    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)

    testImplementation(libs.junit)
    testImplementation(libs.json)
}
