plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ru.dudka.courier"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.dudka.courier"
        minSdk = 24
        targetSdk = 34
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = "1.0"
        buildConfigField("String", "COURIER_URL", "\"${project.findProperty("courierUrl") ?: "https://example.com/api/courier/app"}\"")
    }

    // Подпись приложения. Ключ лежит в проекте — чтобы обновления ставились поверх старой версии.
    signingConfigs {
        create("release") {
            storeFile = file("courier.keystore")
            storePassword = "dudka-courier"
            keyAlias = "courier"
            keyPassword = "dudka-courier"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
}
