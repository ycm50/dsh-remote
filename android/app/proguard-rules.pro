# Release 使用 R8（proguard-android-optimize.txt）。这里只保留需要反射 / 动态加载的部分。

# ZXing 扫码库：CaptureActivity / 解码器由库内部按类名和 Intent 启动，整体保留最稳妥。
-keep class com.google.zxing.** { *; }
-keep class com.journeyapps.barcodescanner.** { *; }

# 保留注解与泛型签名（Compose / Kotlin 反射相关工具需要）。
-keepattributes *Annotation*,InnerClasses,Signature,EnclosingMethod,Exceptions

# 项目自身没有反射调用的模型，保持默认混淆即可。
-dontwarn org.jetbrains.annotations.**
