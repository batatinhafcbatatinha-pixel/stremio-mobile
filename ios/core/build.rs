//! On the iPhone libmpv comes with the app (MPVKit). For the tests on a
//! computer, it is the system's.
fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("ios") {
        println!("cargo:rustc-link-lib=mpv");
    }
}
