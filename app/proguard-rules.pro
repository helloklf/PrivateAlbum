# 藏图 R8 规则

# ONNX Runtime：Java 类通过 JNI 被 native 代码调用，且内部有反射/服务加载
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# 保留行号信息，便于看混淆后的崩溃堆栈（配合 app/build/outputs/mapping/release/mapping.txt）
-keepattributes SourceFile,LineNumberTable

# Shizuku UserService 通过反射按类名实例化（FileMoverService::class.java.name），
# 必须保留类名、公开无参构造和 onTransact，否则 R8 会裁掉成员导致 InstantiationException
-keep class com.cangtu.app.data.FileMoverService { *; }
