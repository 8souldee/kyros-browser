-keepattributes *Annotation*
-dontwarn com.google.zxing.**
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
