# Add project specific ProGuard rules here.
-keep class com.example.eaexecutiveassistant.** { *; }
-keep class com.google.firebase.** { *; }
-keep class com.google.ai.** { *; }
-dontwarn com.google.**
-keep class androidx.room.** { *; }
-keepattributes Signature
-keepattributes *Annotation*
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }
