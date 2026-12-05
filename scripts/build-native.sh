#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ ! -f "${ANDROID_NDK_HOME:-}/source.properties" ]]; then
    export ANDROID_NDK_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/30.0.16248370"
fi
read -r -a native_targets <<< "${IROH_ADB_ABIS:-arm64-v8a}"
native_args=()
for native_target in "${native_targets[@]}"; do native_args+=(-t "$native_target"); done
cargo ndk "${native_args[@]}" -P 26 -o android/app/src/main/jniLibs build --manifest-path native/Cargo.toml --release --lib --locked -j 6
