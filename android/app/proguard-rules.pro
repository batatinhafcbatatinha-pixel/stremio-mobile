# JNI: the Rust core and libmpv call into these classes by name.
-keep class io.github.batatinha.stremio.Native { *; }
-keep class dev.jdtech.mpv.** { *; }
# The WebView calls the bridge's @JavascriptInterface methods by name.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
