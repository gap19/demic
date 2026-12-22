# Attributes required by Room, Kotlinx Serialization, and the WebView JavaScript bridge.
-keepattributes JavascriptInterface,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Reflow models are serialized to the on-device manifest and must keep their names.
-keep class io.github.gap19.demic.core.** { *; }
-keep class io.github.gap19.demic.data.** { *; }

# Methods exposed to reader.js through addJavascriptInterface.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# PDFBox-Android loads fonts, filters, and resources reflectively.
-keep class com.tom_roush.** { *; }
-dontwarn com.gemalto.jp2.**
-dontwarn javax.**
-dontwarn org.bouncycastle.**
