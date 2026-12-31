plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

/**
 * 识别引擎插件包：不是给用户安装的独立 App，而是把识别相关代码 + ML Kit/ONNX Runtime 原生库 + 模型
 * 打成一个 APK，由宿主 App 下载到私有目录后再用 DexClassLoader / 自定义 AssetManager 在进程内加载。
 */
android {
    namespace = "com.cangtu.app.engine"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cangtu.app.enginepack"
        minSdk = 30
        targetSdk = 35
        // 插件包版本（与宿主版本独立演进），宿主安装时读取 versionCode/versionName 做校验与展示
        versionCode = 2
        versionName = "1.1.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        resourceConfigurations += listOf("zh", "en")
        // 宿主读取的引擎接口版本号，接口不兼容时宿主会拒绝加载旧插件
        manifestPlaceholders["engineApi"] = "1"
        manifestPlaceholders["pluginApi"] = "1"
    }

    buildTypes {
        release {
            // 插件依赖（ML Kit 组件注册器等）大量通过反射使用，不能开启 R8 混淆裁剪
            isMinifyEnabled = false
            // 与宿主 App 使用同一签名证书，宿主据此校验下载回来的引擎包确实由自己发布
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
        // ONNX 模型需以不压缩方式存入 APK，AssetManager.openFd 才能直接映射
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
                "cangtu-engine-$version-${buildType.name}.zip"
        }
    }
}

dependencies {
    implementation(project(":engine-common"))
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.mlkit.face.detection)
    implementation(libs.mlkit.text.recognition.chinese)
    // ONNX Runtime 改由运行时插件提供（宿主以运行时插件 ClassLoader 作为父加载器）
    compileOnly(libs.onnxruntime.android)
}
