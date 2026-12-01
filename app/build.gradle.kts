plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val wave1LocalToneEnabled = providers.gradleProperty("wave1LocalTone")
    .map { it == "true" }
    .orElse(false)
val wave2SipAudioEnabled = providers.gradleProperty("wave2SipAudio")
    .map { it == "true" }
    .orElse(false)
val wave2MicIsolationEnabled = providers.gradleProperty("wave2MicIsolation")
    .map { it == "true" }
    .orElse(false)
val wave2ReceiverIsolationEnabled = providers.gradleProperty("wave2ReceiverIsolation")
    .map { it == "true" }
    .orElse(false)

if (wave1LocalToneEnabled.get() && wave2SipAudioEnabled.get()) {
    throw GradleException("wave1LocalTone and wave2SipAudio are mutually exclusive debug modes")
}

android {
    namespace = "com.callagent.gateway"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.callagent.gateway"
        minSdk = 26
        targetSdk = 34
        versionCode = 382
        versionName = "2.10.0-multimedia9"
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            buildConfigField("boolean", "WAVE1_LOCAL_TONE", wave1LocalToneEnabled.get().toString())
            buildConfigField("boolean", "WAVE2_SIP_AUDIO", wave2SipAudioEnabled.get().toString())
            buildConfigField("boolean", "WAVE2_MIC_ISOLATION", wave2MicIsolationEnabled.get().toString())
            buildConfigField("boolean", "WAVE2_RECEIVER_ISOLATION", wave2ReceiverIsolationEnabled.get().toString())
        }
        release {
            isMinifyEnabled = false
            buildConfigField("boolean", "WAVE1_LOCAL_TONE", "false")
            buildConfigField("boolean", "WAVE2_SIP_AUDIO", "false")
            buildConfigField("boolean", "WAVE2_MIC_ISOLATION", "false")
            buildConfigField("boolean", "WAVE2_RECEIVER_ISOLATION", "false")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    ndkVersion = "26.3.11579264"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    // android.jar's org.json is a stub in JVM unit tests; use the real implementation there.
    testImplementation("org.json:json:20231013")
}
