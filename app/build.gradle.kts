plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.cangtu.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cangtu.app"
        // 只支持 Android 11（API 30）及以上，系统回收站、分区存储等能力可直接使用
        minSdk = 30
        targetSdk = 35
        versionCode = 21
        versionName = "1.10.1"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        // 只保留中英文资源，去掉依赖库里其它几十种语言的字符串
        resourceConfigurations += listOf("zh", "en")
    }

    // 不再区分 full / lite：识别引擎（模型 + ML Kit + ONNX Runtime）改由应用内下载的插件包提供，
    // 插件包见 :engine-plugin 模块，宿主通过 EngineManager 在进程内加载，未安装时退化为轻量扫描模式
    buildTypes {
        release {
            // R8 混淆 + 压缩代码 + 移除无用资源
            isMinifyEnabled = true
            isShrinkResources = true
            // 个人使用：用 debug 签名，便于直接覆盖安装现有版本且保留数据
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    // 输出文件名带上版本名，如 cangtu-1.10.0-release.apk
    @Suppress("DEPRECATION")
    applicationVariants.all {
        val version = versionName
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                "cangtu-$version-${buildType.name}.apk"
        }
    }
}

dependencies {
    implementation(project(":engine-common"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.coil.compose)
    implementation(libs.libsu.core)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.okhttp)
    // 读取照片 EXIF 里的拍摄地点（媒体库 LATITUDE/LONGITUDE 在新系统上可能为 null）
    implementation(libs.androidx.exifinterface)

    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
}
