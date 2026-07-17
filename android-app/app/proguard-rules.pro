# ML Kit discovers bundled recognizers through metadata and reflection.
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# OkHttp ships its own consumer rules; retain generic signatures used by Kotlin callbacks.
-keepattributes Signature,InnerClasses,EnclosingMethod
