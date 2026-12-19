# Linux Sandbox Prototype

This repository contains the Android ARM64 Linux sandbox prototype.

## Included

- Android application and launcher activity.
- GitHub repository importer.
- Project compatibility analyser.
- Rust build planning and JNI core.
- PRoot setup scripts and toolchain manifest examples.

## Current status

- Source code is present in this repository.
- No APK is included.
- No production Linux ARM64 compiler bundle is included.
- No Linux ARM64 sysroot is included.
- No successful Android build or device test is claimed.
- Native Linux GUI application display is not implemented.
- Wasmi execution is separate from native Linux ELF execution.

## Build safety

The previous build worker executed imported Cargo projects under the app UID.
That exposed app-private data to repository build scripts and procedural macros.

The build worker now fails closed. It does not launch Cargo, rustc, linkers,
build scripts, procedural macros, or other imported executables.

Do not enable native builds until a dedicated isolated service exists.
Pass source archives and outputs through narrowly scoped file descriptors.
Do not grant the isolated process broad access to app-private directories.
Apply CPU, memory, process-count, disk, time, and output limits.
Treat PRoot as a compatibility layer, not a security boundary.

See [SECURITY.md](SECURITY.md) for the required isolation design.

## Target architecture

The intended build output is Linux ARM64 GNU userspace
(`aarch64-unknown-linux-gnu`), not Android/Bionic executables.

The compiler host, linker, and sysroot must match the selected Linux target.
Android ARM64 native libraries are not interchangeable with Linux ARM64 tools.
