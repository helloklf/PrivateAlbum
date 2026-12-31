# 藏图 R8 规则

# 识别引擎插件相关：共享接口/模型类的 keep 规则由 engine-common 模块的 consumer-rules.pro 提供；
# 插件通过反射按类名 "com.cangtu.app.analysis.EngineProvider" 创建，宿主无需保留该类（不在宿主 dex 中）

# 保留行号信息，便于看混淆后的崩溃堆栈（配合 app/build/outputs/mapping/release/mapping.txt）
-keepattributes SourceFile,LineNumberTable

# Shizuku UserService 通过反射按类名实例化（FileMoverService::class.java.name），
# 必须保留类名、公开无参构造和 onTransact，否则 R8 会裁掉成员导致 InstantiationException
-keep class com.cangtu.app.data.FileMoverService { *; }
