plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val enableNative = providers.gradleProperty("enableNative")
    .map { it.toBoolean() }
    .getOrElse(false)

android {
    namespace = "com.silas.codriver"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.silas.codriver"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"

        if (enableNative) {
            ndk {
                abiFilters.add("arm64-v8a")
            }
        }
    }

    if (enableNative) {
        ndkVersion = "30.0.16248370"
        externalNativeBuild {
            cmake {
                path = file("src/main/jni/CMakeLists.txt")
                version = "3.22.1"
            }
        }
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

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    testImplementation("junit:junit:4.13.2")
}
