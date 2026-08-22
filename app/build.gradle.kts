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
        versionCode = 376
        versionName = "2.8.98"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-multimedia9"
            buildConfigField("boolean", "WAVE1_LOCAL_TONE", wave1LocalToneEnabled.get().toString())
            buildConfigField("boolean", "WAVE2_SIP_AUDIO", wave2SipAudioEnabled.get().toString())
        }
        release {
            isMinifyEnabled = false
            buildConfigField("boolean", "WAVE1_LOCAL_TONE", "false")
            buildConfigField("boolean", "WAVE2_SIP_AUDIO", "false")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        buildConfig = true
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
    testImplementation("junit:junit:4.13.2")
}
