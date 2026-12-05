plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.quiet.launcher"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "dev.quiet.launcher"
        minSdk = 28
        targetSdk = 35
        versionCode = providers.gradleProperty("quietVersionCode").map(String::toInt).orElse(16778243).get()
        versionName = providers.gradleProperty("quietVersionName").orElse("0.4.3-rc1").get()
        manifestPlaceholders["quietAppLabel"] = "Quiet"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".prototype"
            manifestPlaceholders["quietAppLabel"] = "Quiet (Compose 試作)"
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        release {
            ndk {
                abiFilters += "arm64-v8a"
            }
        }
    }

    sourceSets["main"].res.srcDir("../res")

    buildFeatures {
        compose = true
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
    implementation(project(":quiet-core-android"))
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
}
