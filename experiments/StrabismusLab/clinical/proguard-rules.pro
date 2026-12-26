# MediaPipe JNI 会按类名和签名回调。其余无引用研究功能由 R8 裁剪。
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
-keep class com.google.mediapipe.framework.** { *; }
-keep class com.google.mediapipe.tasks.core.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }

# 发布的 MediaPipe AAR 未携带模板和性能剖析协议，临床入口从不加载这两种图。
-dontwarn com.google.mediapipe.proto.CalculatorProfileProto$CalculatorProfile
-dontwarn com.google.mediapipe.proto.GraphTemplateProto$CalculatorGraphTemplate
