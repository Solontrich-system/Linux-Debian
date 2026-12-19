#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

if ! command -v cargo >/dev/null 2>&1; then
  echo "Rust Cargo is required. Install Rust on your desktop build machine." >&2
  exit 1
fi
if ! command -v cargo-ndk >/dev/null 2>&1; then
  echo "Install cargo-ndk with: cargo install cargo-ndk" >&2
  exit 1
fi
if [[ -z "${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}" ]]; then
  echo "Set ANDROID_NDK_HOME to your installed Android NDK directory." >&2
  exit 1
fi

cargo ndk -t arm64-v8a -o app/src/main/jniLibs build --manifest-path rust-core/Cargo.toml --release
LIB="app/src/main/jniLibs/arm64-v8a/liblinux_sandbox.so"
if [[ ! -f "$LIB" ]]; then
  echo "Native library was not produced at $LIB" >&2
  exit 1
fi
printf 'Built Android ARM64 Rust bridge: %s\n' "$LIB"
