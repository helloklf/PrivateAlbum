plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.cangtu.app.enginecommon"
    compileSdk = 35

    defaultConfig {
        minSdk = 30
        // 宿主与识别引擎插件共享的接口/模型类，名字和字段必须保留，否则插件类加载后类型对不上
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
