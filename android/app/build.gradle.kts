plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.pinit.mobile"
    compileSdk = 35

    val pinitVersionName = (project.findProperty("PINIT_VERSION_NAME") as String?)?.ifBlank { null } ?: "0.1.0"
    val pinitVersionCode = (project.findProperty("PINIT_VERSION_CODE") as String?)?.toIntOrNull() ?: 10000
    val pinitChannel = (project.findProperty("PINIT_CHANNEL") as String?)?.ifBlank { null } ?: "stable"

    defaultConfig {
        applicationId = "app.pinit.mobile"
        minSdk = 24
        targetSdk = 35
        versionCode = pinitVersionCode
        versionName = pinitVersionName
        buildConfigField("String", "UPDATE_CHANNEL", "\"$pinitChannel\"")
    }

    buildFeatures {
        buildConfig = true
    }

    val keystorePath = System.getenv("ANDROID_KEYSTORE_PATH")?.ifBlank { null }
        ?: System.getenv("ANDROID_KEYSTORE_FILE")?.ifBlank { null }
    val keystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
    val releaseKeyAlias = System.getenv("ANDROID_KEY_ALIAS")
    val releaseKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")
    val hasReleaseSigning = !keystorePath.isNullOrBlank()
        && !keystorePassword.isNullOrBlank()
        && !releaseKeyAlias.isNullOrBlank()
        && !releaseKeyPassword.isNullOrBlank()

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isDebuggable = true
            isMinifyEnabled = false
        }
        getByName("release") {
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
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
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
}
