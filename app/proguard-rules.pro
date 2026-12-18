# The app uses no reflection; CameraX, Compose and AndroidX ship their own consumer rules.
# Keep line numbers so crash stack traces stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# R8 full mode strips <init>() from classes matched by firebase-components' legacy rule,
# causing MlKitComponentDiscoveryService to throw NoSuchMethodException at runtime in release
# APKs and silently forcing FLASH+ into unmasked fallback. Keep all registrars and ML Kit intact.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
    *;
}
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_mediapipe.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_segmentation_bundled.** { *; }
-keep class org.tensorflow.lite.** { *; }
