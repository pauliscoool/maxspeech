fn main() {
    // sherpa-onnx DLLs are only present once the user downloads the on-device model.
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        println!("cargo:rustc-link-arg=/DELAYLOAD:sherpa-onnx-c-api.dll");
        println!("cargo:rustc-link-arg=/DELAYLOAD:onnxruntime.dll");
        println!("cargo:rustc-link-lib=delayimp");
    }
    tauri_build::build()
}
