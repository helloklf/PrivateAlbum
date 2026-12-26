# 藏图 R8 规则

# ONNX Runtime：Java 类通过 JNI 被 native 代码调用，且内部有反射/服务加载
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# 保留行号信息，便于看混淆后的崩溃堆栈（配合 app/build/outputs/mapping/release/mapping.txt）
-keepattributes SourceFile,LineNumberTable
