plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.mrautio.sensormonitor"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.mrautio.sensormonitor"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
    }

    // Instances of the app that install side by side, each with a service of its own, so that two listeners of
    // different rate hints can listen to the same sensor at once: assembleADebug and assembleBDebug, or
    // assembleDebug for both. Add a letter and the color of its launcher icon and notifications to have more.
    flavorDimensions += "instance"
    productFlavors {
        mapOf("a" to "#2E7D32", "b" to "#1565C0").forEach { (instance, color) ->
            create(instance) {
                dimension = "instance"
                applicationIdSuffix = ".$instance"
                resValue("string", "app_name", "Sensor Monitor ${instance.uppercase()}")
                resValue("color", "instance_color", color)
            }
        }
    }

    // Release builds are signed when KEYSTORE_FILE and KEYSTORE_PASSWORD are set, and unsigned otherwise.
    val keystoreFile = providers.environmentVariable("KEYSTORE_FILE").orNull
    if (keystoreFile != null) {
        signingConfigs.create("release") {
            storeFile = file(keystoreFile)
            storePassword = providers.environmentVariable("KEYSTORE_PASSWORD").get()
            keyAlias = "sensormonitor"
            keyPassword = storePassword
            // v3 allows the key to be rotated later; v3.1 is only used once it has been.
            enableV2Signing = false
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        resValues = true
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
}
