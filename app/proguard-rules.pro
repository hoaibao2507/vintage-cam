# The app uses no reflection; CameraX, Compose and AndroidX ship their own consumer rules.
# Keep line numbers so crash stack traces stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep ML Kit Selfie Segmentation components intact under R8 minification.
-keep class com.google.mlkit.vision.segmentation.** { *; }
