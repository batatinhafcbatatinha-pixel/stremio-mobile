# JNI: the Rust core and libmpv call into these classes by name.
-keep class io.github.batatinha.stremio.Native { *; }
-keep class io.github.batatinha.stremio.core.Core {
    native <methods>;
    public static void onEvent(java.lang.String);
}
-keep class dev.jdtech.mpv.** { *; }
