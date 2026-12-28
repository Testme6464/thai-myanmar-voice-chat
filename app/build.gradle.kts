plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tryo.thaimyanmarvoicechat"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tryo.thaimyanmarvoicechat"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "1.1.7"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
