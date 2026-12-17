plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.volumen.nativeapi"
    compileSdk = 36
    ndkVersion = "30.0.16248370"

    defaultConfig {
        minSdk = 26
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/libqjs.so"
            keepDebugSymbols += "**/libffmpeg.so"
        }
    }
}
