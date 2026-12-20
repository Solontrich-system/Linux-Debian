# Linux Sandbox Prototype

This repository contains the Android ARM64 Linux sandbox prototype.

## Included

- Android application and launcher activity.
- GitHub repository importer and static compatibility analyser.
- Rust build planning and JNI core.
- PRoot ARM64 packaging helper.
- Rootfs archive import and validation.

## Debian virtual drive

The app creates a private virtual drive at `filesDir/drives/debian-arm64`.
It contains separate folders for the Debian rootfs, imported apps, downloads and cache.
This is an app-managed directory, not a partition or mounted disk image.
Android manages the physical storage and reports available space.
The drive metadata records Debian 13, ARM64 and a 2 GiB configured import limit.
The current Rust rootfs importer also enforces a 2 GiB expanded archive limit.
Removing the app removes this private drive unless the user exports its contents.

## Build a Debian 13 ARM64 rootfs

The Debian netinst ISO is an installer, not an installed root filesystem.
Build the minimal rootfs on a Debian or Ubuntu Linux computer:

```sh
sudo apt-get update
sudo apt-get install mmdebstrap qemu-user-static binfmt-support
chmod +x scripts/build-debian-rootfs.sh
sudo scripts/build-debian-rootfs.sh
```

On an ARM64 Linux build host, QEMU is not needed.
On other architectures, install QEMU user emulation and register binfmt.
The script uses Debian's signed APT metadata and package verification.
It creates `dist/debian-trixie-arm64-rootfs.tar.gz` and a SHA-256 file.
The app importer expects the archive's root directory to contain `bin/sh`.
The current importer rejects archives exceeding 2 GiB expanded data.
Copy both generated files to your phone:
`debian-trixie-arm64-rootfs.tar.gz` and its `.sha256` sidecar.
In the app, select the archive first, then select its checksum file.
The app verifies SHA-256 before extraction and rejects oversized files.
It checks available storage before starting extraction.
Do not install the netinst ISO into the app's rootfs folder.

## Runtime setup

Run `python3 scripts/fetch-proot-android.py` on a desktop build machine.
The helper verifies the downloaded archive checksum and ELF architecture.
Gradle packages PRoot and its loader through `jniLibs/arm64-v8a`.
The app expects the files inside Android's native library directory.

Import a compatible ARM64 Linux rootfs archive through the app interface.
The Rust importer stages extraction before replacing an existing rootfs.
It rejects unsafe paths and special device entries.
It limits archives to 200,000 entries and 2 GiB expanded data.

## Current status

- Source code is present in this repository.
- No APK is included.
- No successful Android build or device test is claimed.
- PRoot binaries are generated locally and are not committed.
- Native Linux application execution remains disabled.
- An isolated Android service is still required before execution.
- Native Linux GUI application display is not implemented.
- Wasmi execution is separate from native Linux ELF execution.

## Security

PRoot provides userspace compatibility through ptrace.
It is not a strong security boundary against hostile native applications.
Do not run imported application code inside the main app process.
Do not enable builds until the isolated build worker is implemented.
See [SECURITY.md](SECURITY.md) for the required isolation design.

## Rust build target

The intended output is Linux ARM64 GNU userspace: `aarch64-unknown-linux-gnu`.
The compiler host, linker, and sysroot must match the selected target.
Android ARM64 and Linux ARM64 executables use different C library environments.
