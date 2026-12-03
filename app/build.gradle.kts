import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.binnacle.obd"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.binnacle.obd"
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 60
        versionName = (project.findProperty("appVersionName") as String?) ?: "2.0.0"
    }

    // Release signing key lives outside the repo. Supply it via local.properties (gitignored)
    // or environment variables (CI):
    //   omnifarious.storeFile / OMNI_STORE_FILE        path to the keystore
    //   omnifarious.storePassword / OMNI_STORE_PASSWORD
    //   omnifarious.keyAlias / OMNI_KEY_ALIAS
    //   omnifarious.keyPassword / OMNI_KEY_PASSWORD
    // Without them, builds use the standard Android debug key (fine for contributors, but the
    // APK cannot update an installed official build).
    val localProps = Properties().apply {
        rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }
    fun signingValue(prop: String, env: String): String? =
        (localProps.getProperty(prop) ?: System.getenv(env))?.takeIf { it.isNotBlank() }
    val storePath = signingValue("omnifarious.storeFile", "OMNI_STORE_FILE")
    val hasReleaseKey = storePath != null && file(storePath).exists()

    signingConfigs {
        if (hasReleaseKey) {
            create("omnifarious") {
                storeFile = file(storePath!!)
                storePassword = signingValue("omnifarious.storePassword", "OMNI_STORE_PASSWORD")
                keyAlias = signingValue("omnifarious.keyAlias", "OMNI_KEY_ALIAS")
                keyPassword = signingValue("omnifarious.keyPassword", "OMNI_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("omnifarious")
        }
        release {
            isMinifyEnabled = false
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("omnifarious")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
