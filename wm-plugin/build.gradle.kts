plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

/**
 * 去水印插件包：LaMa 512 图像修复模型（int8 权重约 62MB）+ 自动检测/修复代码，
 * 复用运行时插件里的 ONNX Runtime；若识别引擎插件已安装，还会复用其中的 ML Kit OCR
 * 辅助定位右下角文字水印（未安装时自动识别直接跳过，由用户手动框选）。
 * 不是独立 App，testOnly 防止误装；输出为 zip，由宿主进程内加载。
 */
android {
    namespace = "com.cangtu.app.wm"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cangtu.app.wmpack"
        minSdk = 30
        targetSdk = 35
        versionCode = 4
        versionName = "1.0.3"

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
                "cangtu-wm-$version-${buildType.name}.zip"
        }
    }
}

dependencies {
    implementation(project(":engine-common"))
    // ONNX Runtime 由运行时插件提供（宿主以运行时插件的 ClassLoader 作为父加载器）
    compileOnly(libs.onnxruntime.android)
    // 文字识别沿用识别引擎插件里的 ML Kit（仅编译期引用，运行时反射调用，未安装引擎时自动跳过）
    compileOnly(libs.mlkit.text.recognition.chinese)
}
