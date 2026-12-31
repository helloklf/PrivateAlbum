plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

/**
 * 骁龙超分 NPU 加速插件：Qualcomm AI Hub 导出的 Real-ESRGAN General-x4v3 TFLite 模型
 * + TensorFlow Lite + QNN Delegate，调用 Hexagon NPU（HTP FP16）。
 * 仅高通机型可用；其它机型在插件管理处隐藏，超分仍走 CPU 插件。
 * 不是独立 App，testOnly 防止误装；由宿主进程内加载。
 */
android {
    namespace = "com.cangtu.app.srqnn"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cangtu.app.srqnnpack"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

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
        noCompress += "tflite"
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    applicationVariants.all {
        val version = versionName
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                "cangtu-sr-qnn-$version-${buildType.name}.zip"
        }
    }
}

dependencies {
    implementation(project(":engine-common"))
    implementation("org.tensorflow:tensorflow-lite:2.17.0")
    implementation("com.qualcomm.qti:qnn-runtime:2.50.0")
    implementation("com.qualcomm.qti:qnn-litert-delegate:2.50.0")
}
