plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Постоянный ключ подписи берётся из секретов GitHub (в репозитории его нет).
val envStore = System.getenv("STRAZIA_KEYSTORE")
val envPass = System.getenv("STRAZIA_KS_PASS")

android {
    namespace = "ru.strazia.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.strazia.app"
        minSdk = 29          // Android 10+: сохранение в «Загрузки» без разрешений
        targetSdk = 35
        versionCode = 13
        versionName = "0.7.1"
    }

    signingConfigs {
        if (!envStore.isNullOrBlank() && !envPass.isNullOrBlank()) {
            create("strazo") {
                storeFile = file(envStore)
                storePassword = envPass
                keyAlias = "strazia"
                keyPassword = envPass
            }
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("strazo")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Один постоянный ключ — обновления ставятся поверх без удаления
            signingConfig = signingConfigs.findByName("strazo") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += "html" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.webkit:webkit:1.13.0")
}
