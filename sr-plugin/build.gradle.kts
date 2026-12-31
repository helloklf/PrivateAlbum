plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

/**
 * 超分插件包：Real-ESRGAN general-x4v3 模型 + 分块推理代码（复用运行时插件里的 ONNX Runtime）。
 * 不是独立 App，testOnly 防止误装；输出为 zip，由宿主进程内加载。
 */
android {
    namespace = "com.cangtu.app.sr"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cangtu.app.srpack"
        minSdk = 30
        targetSdk = 35
        versionCode = 5
        versionName = "1.2.1"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        resourceConfigurations += listOf("zh", "en")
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
    kotlinOptions {
        jvmTarget = "17"
    }
    androidResources {
        noCompress += "onnx"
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
                "cangtu-sr-$version-${buildType.name}.zip"
        }
    }
}

dependencies {
    implementation(project(":engine-common"))
    // ONNX Runtime 由运行时插件提供（宿主以运行时插件的 ClassLoader 作为父加载器）
    compileOnly(libs.onnxruntime.android)
}
