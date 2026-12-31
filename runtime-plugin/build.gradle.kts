plugins {
    alias(libs.plugins.android.application)
}

/**
 * 插件运行时包：只包含 ONNX Runtime（Java 类 + arm64 原生库），供识别引擎、超分等
 * 功能插件共享，避免每个插件都重复打包约 28MB 的 ORT。不是独立 App，testOnly 防止误装。
 */
android {
    namespace = "com.cangtu.app.runtime"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cangtu.app.runtimepack"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        manifestPlaceholders["pluginApi"] = "1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    applicationVariants.all {
        val version = versionName
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                "cangtu-runtime-$version-${buildType.name}.zip"
        }
    }
}

dependencies {
    implementation(libs.onnxruntime.android)
}
