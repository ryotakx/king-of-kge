use std::env;
use std::path::PathBuf;

fn main() {
    let manifest_dir =
        PathBuf::from(env::var("CARGO_MANIFEST_DIR").expect("CARGO_MANIFEST_DIR is set"));
    let repo_root = manifest_dir
        .parent()
        .and_then(|p| p.parent())
        .and_then(|p| p.parent())
        .expect("repo root")
        .to_path_buf();

    let shared_audio = repo_root.join("shared").join("audio");
    let android_cpp = repo_root
        .join("android")
        .join("app")
        .join("src")
        .join("main")
        .join("cpp");
    let tools_dir = repo_root.join(".tools");
    let rubberband = tools_dir.join("rubberband");
    let dr_libs = tools_dir.join("dr_libs");

    let rubberband_single = rubberband.join("single").join("RubberBandSingle.cpp");
    let dr_flac_h = dr_libs.join("dr_flac.h");
    if !rubberband_single.is_file() || !dr_flac_h.is_file() {
        panic!(
            "Missing native audio dependencies in {}. Run `./deploy.sh prepare` (or `windows\\build.ps1`) first.",
            tools_dir.display()
        );
    }

    let bridge_cpp = manifest_dir.join("native").join("win_audio_bridge.cpp");
    let bridge_h = manifest_dir.join("native").join("win_audio_bridge.h");
    let vocal_sep_cpp = android_cpp.join("vocal_separation.cpp");

    println!("cargo:rerun-if-changed={}", bridge_cpp.display());
    println!("cargo:rerun-if-changed={}", bridge_h.display());
    println!(
        "cargo:rerun-if-changed={}",
        shared_audio.join("engine.hpp").display()
    );
    println!(
        "cargo:rerun-if-changed={}",
        shared_audio.join("onnx_model_contract.hpp").display()
    );
    println!("cargo:rerun-if-changed={}", vocal_sep_cpp.display());
    println!(
        "cargo:rerun-if-changed={}",
        android_cpp.join("vocal_separation.h").display()
    );
    println!("cargo:rerun-if-env-changed=KAREOKE_ORT_INCLUDE_DIR");

    let mut build = cc::Build::new();
    build
        .cpp(true)
        .file(&bridge_cpp)
        .file(&vocal_sep_cpp)
        .file(&rubberband_single)
        .include(manifest_dir.join("native"))
        .include(&shared_audio)
        .include(&android_cpp)
        .include(&rubberband)
        .include(&dr_libs);

    let ort_include = env::var("KAREOKE_ORT_INCLUDE_DIR")
        .ok()
        .map(PathBuf::from)
        .filter(|dir| dir.join("onnxruntime_c_api.h").is_file())
        .or_else(|| {
            let bundled = tools_dir
                .join("onnxruntime-windows-1.23.2")
                .join("include");
            bundled.join("onnxruntime_c_api.h").is_file().then_some(bundled)
        });

    if let Some(dir) = ort_include {
        build.include(dir);
        build.define("KAREOKE_HAS_ONNXRUNTIME_C_API", "1");
    }

    if build.get_compiler().is_like_msvc() {
        build
            .flag("/std:c++17")
            .flag("/EHsc")
            .flag("/utf-8")
            .define("_CRT_SECURE_NO_WARNINGS", None)
            .define("_USE_MATH_DEFINES", None)
            .define("NOMINMAX", None);
    } else {
        build.flag_if_supported("-std=c++17");
    }

    build.compile("kareoke_win_audio");

    let target_os = env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    if target_os != "windows" && env::var_os("CARGO_FEATURE_DUMMY").is_none() {
        // Keep dlopen available when testing ORT loading on POSIX hosts.
        println!("cargo:rustc-link-lib=dl");
    }
}
