plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.atomicfu")
    id("dev.gobley.cargo")
    id("dev.gobley.uniffi")
}

android {
    namespace = "dev.quiet.core"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 28
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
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

cargo {
    packageDirectory = file("../../quiet-core-ffi")
}

uniffi {
    generateFromLibrary {
        packageName = "dev.quiet.core"
    }
}

dependencies {
    api("net.java.dev.jna:jna:5.18.1@aar")
}
