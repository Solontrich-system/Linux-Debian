# Rust Linux ARM64 toolchain contract

The APK must package Android-host executables for Cargo and rustc, plus a
Linux ARM64 GNU linker. The Linux target sysroot belongs under app-private
storage at `toolchains/linux-aarch64/sysroot`.

Expected APK native-library entries:

- `libcargo.so`: Android ARM64 Cargo executable, packaged as an executable ELF.
- `librustc.so`: Android ARM64 rustc executable, packaged as an executable ELF.
- `libaarch64-linux-gnu-gcc.so`: Android ARM64 cross-linker executable.

The names use Android's native library extraction path. They are executable
programs, not shared libraries. Confirm executable launch behavior on each
supported Android release before shipping.

The source archive does not include these large compiler binaries or the Linux
sysroot. The build worker stays disabled until all required files exist. A
production release needs pinned toolchain versions, checksums, licences, and
reproducible packaging. Never fetch an unverified compiler at runtime.
