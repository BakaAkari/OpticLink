# Optic Link unified R8 rules
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Keep camera protocol & model classes across drivers
-keep class pl.mwgo.ffsync.** { *; }
-keep class io.github.bakaakari.lumixlink.protocol.** { *; }
-keep class io.github.bakaakari.opticlink.api.** { *; }

# Keep Media3 / ExoPlayer reflection hooks
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.**
