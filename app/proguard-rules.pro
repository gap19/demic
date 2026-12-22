# Keep Room and Kotlinx Serialization classes intact
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class io.github.gap19.demic.core.** { *; }
-keep class io.github.gap19.demic.data.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
