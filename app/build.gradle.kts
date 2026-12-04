plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.maqamstudio.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.maqamstudio.app"
        minSdk = 23
        targetSdk = 35
        versionCode = 24
        versionName = "0.16.6"
    }

    signingConfigs {
        val storePath = System.getenv("MAQAM_KEYSTORE_PATH")
        val storePasswordValue = System.getenv("MAQAM_KEYSTORE_PASSWORD")
        val aliasValue = System.getenv("MAQAM_KEY_ALIAS")
        val keyPasswordValue = System.getenv("MAQAM_KEY_PASSWORD")
        if (!storePath.isNullOrBlank() && !storePasswordValue.isNullOrBlank() &&
            !aliasValue.isNullOrBlank() && !keyPasswordValue.isNullOrBlank()) {
            create("stable") {
                storeFile = file(storePath)
                storePassword = storePasswordValue
                keyAlias = aliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        getByName("debug") {
            val stableSigning = signingConfigs.findByName("stable")
            if (stableSigning != null) signingConfig = stableSigning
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
    testImplementation("junit:junit:4.13.2")
}
