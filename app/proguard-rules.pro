# OpenCV is called from native code (JNI) by exact class and method names.
-keep class org.opencv.** { *; }
-dontwarn org.opencv.**

# Keep native method names for any JNI class.
-keepclasseswithmembernames class * { native <methods>; }

# Keep line numbers so crash reports stay readable.
-keepattributes SourceFile,LineNumberTable
