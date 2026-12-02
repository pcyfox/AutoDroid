plugins {
    id("com.android.application")
}

android {
    namespace = "com.autodroid.assistant"

    compileSdk {
        version = release(37) {
            minorApiLevel = 0
        }
    }

    defaultConfig {
        applicationId = "com.autodroid.assistant"
        minSdk = 37
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }
}
