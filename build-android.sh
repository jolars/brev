#!/usr/bin/env bash
set -euo pipefail

tools="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK}/toolchains/llvm/prebuilt/linux-x86_64/bin"
for abi in arm64-v8a x86_64; do
  case "$abi" in
    arm64-v8a) target=aarch64-linux-android ;;
    x86_64) target=x86_64-linux-android ;;
  esac
  compiler="$tools/${target}28-clang"
  key=${target//-/_}
  env "CC_$key=$compiler" "AR_$key=$tools/llvm-ar" \
    "CARGO_TARGET_${key^^}_LINKER=$compiler" \
    "CARGO_TARGET_${key^^}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384" \
    cargo build --locked --lib --release --target "$target"
  install -Dm755 "${CARGO_TARGET_DIR:-target}/$target/release/libepost.so" "app/build/rust/$abi/libepost.so"
done
