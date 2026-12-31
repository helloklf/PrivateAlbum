# 宿主与识别引擎插件共享的接口/模型类：插件是独立编译的，宿主混淆后类名/成员名必须保持原样
-keep class com.cangtu.app.analysis.RecognitionEngine { *; }
-keep interface com.cangtu.app.analysis.RecognitionEngine { *; }
-keep class com.cangtu.app.analysis.RecognitionWorker { *; }
-keep interface com.cangtu.app.analysis.RecognitionWorker { *; }
-keep class com.cangtu.app.analysis.AnalysisResult { *; }
-keep class com.cangtu.app.analysis.ClassificationInput { *; }
-keep class com.cangtu.app.analysis.Decision { *; }
-keep class com.cangtu.app.analysis.ClassifierLogic { *; }
-keep class com.cangtu.app.analysis.ClipLabels { *; }
-keep class com.cangtu.app.analysis.DocumentEvidence { *; }
-keep class com.cangtu.app.analysis.DocumentKeywords { *; }
-keep class com.cangtu.app.analysis.EmbeddingCodec { *; }
-keep class com.cangtu.app.analysis.BitmapLoader { *; }
-keep class com.cangtu.app.analysis.FormatKt { *; }
-keep class com.cangtu.app.data.MediaItem { *; }
-keep class com.cangtu.app.data.PhotoCategory { *; }
-keep class com.cangtu.app.data.ImageObfuscator { *; }
-keep class com.cangtu.app.data.ImageObfuscator$* { *; }

# 插件是单独编译的，与宿主共享的接口/模型方法签名里会带 Kotlin 标准库类型
# （Continuation、CoroutineContext、Function1、DefaultConstructorMarker 等）。宿主 R8 如果把这些
# Kotlin 类/成员改名（如 Continuation -> b2.d），插件调用或实现时方法签名对不上，会报
# AbstractMethodError / NoSuchMethodError，因此标准库保持原样（体积只增加约 1MB）
-keep class kotlin.** { *; }

# 图像处理工具插件接口与结果类型（超分/去水印等插件实现）
-keep class com.cangtu.app.image.** { *; }
