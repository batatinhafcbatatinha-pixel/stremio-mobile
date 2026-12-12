# JNI: the Rust core and libmpv call into these classes by name.
-keep class io.github.batatinha.stremio.Native { *; }
-keep class io.github.batatinha.stremio.core.Core {
    native <methods>;
    public static void onEvent(java.lang.String);
}
-keep class dev.jdtech.mpv.** { *; }

# ML Kit (X-Ray faces) finds its components by name and builds them with their
# no-argument constructor, which R8 full mode removes: in release builds face
# detection never started ("Could not instantiate ...FaceRegistrar").
-keep class * implements com.google.firebase.components.ComponentRegistrar { public <init>(); }
-keep class com.google.mlkit.**.*Registrar { public <init>(); }
