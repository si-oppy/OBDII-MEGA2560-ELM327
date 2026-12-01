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

    signingConfigs {
        create("omnifarious") {
            storeFile = file("omnifarious.keystore")
            storePassword = "REMOVED"
            keyAlias = "omnifarious"
            keyPassword = "REMOVED"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("omnifarious")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("omnifarious")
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
