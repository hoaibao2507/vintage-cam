# The app uses no reflection; CameraX, Compose and AndroidX ship their own consumer rules.
# Keep line numbers so crash stack traces stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# R8 full mode strips <init>() from classes matched by firebase-components:16.1.0's legacy rule
# (`-keep class * implements com.google.firebase.components.ComponentRegistrar` with no member block),
# causing MlKitComponentDiscoveryService to throw NoSuchMethodException on CommonComponentRegistrar,
# VisionCommonRegistrar, and SegmentationRegistrar at runtime. Keep all registrars and ML Kit intact.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
    *;
}
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_mediapipe.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_segmentation_bundled.** { *; }
