# Keep rules for the release build.

# The reader mode talks to the page through @JavascriptInterface methods; R8 must not rename or remove them.
-keepattributes *Annotation*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ML Kit (translation, language detection) finds parts of itself by name
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class com.google.android.odml.** { *; }
-dontwarn com.google.mlkit.**

# the bridges the pages call
-keepclassmembers class com.example.carouselbrowser.** {
    @android.webkit.JavascriptInterface <methods>;
}
