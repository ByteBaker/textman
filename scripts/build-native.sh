#!/bin/sh
set -eu
cd "$(dirname "$0")/.."

# Generate the Kotlin interface from the same Rust source used in the APK.
out="$PWD/app/build/generated"
export CARGO_TARGET_DIR="$PWD/target"
case "$(uname -s)" in
    Darwin) host=darwin-x86_64; ext=dylib ;;
    Linux) host=linux-x86_64; ext=so ;;
    *) echo "Use macOS or x86_64 Linux to build the Android app." >&2; exit 1 ;;
esac

cargo build --lib --locked
cargo run --locked --features bindings --bin bindings -- generate \
    --language kotlin --config crates/organizer/uniffi.toml --no-format --out-dir "$out/uniffi" "target/debug/liborganizer.$ext"

# Android NDK r28 supports 16 KiB pages by default.
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$1/toolchains/llvm/prebuilt/$host/bin/aarch64-linux-android28-clang"
cargo build --release --locked --lib --target aarch64-linux-android
mkdir -p "$out/jniLibs/arm64-v8a"
cp target/aarch64-linux-android/release/liborganizer.so "$out/jniLibs/arm64-v8a/"
