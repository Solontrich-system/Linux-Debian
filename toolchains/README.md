# Android PRoot runtime package

The Android app uses the ARM64 Android build of PRoot.
PRoot is a userspace compatibility tool based on ptrace.
It is not a kernel security boundary for hostile native applications.

## Build-machine setup

Run this script on a desktop build machine with Python 3:

```bash
python3 scripts/fetch-proot-android.py
```

The script fetches the ARM64 release archive and its published SHA-256 list.
It verifies the archive checksum before reading any binary.
It then checks ELF class and machine IDs before writing the files.

Expected files:

- `app/src/main/jniLibs/arm64-v8a/libproot.so`
- `app/src/main/jniLibs/arm64-v8a/libproot-loader.so`
- Optional `app/src/main/jniLibs/arm64-v8a/libproot-loader32.so`

The APK uses Android's legacy JNI library packaging.
Gradle extracts these files into `ApplicationInfo.nativeLibraryDir`.
The app expects PRoot and its loaders at those exact paths.

## Important

The fetch script currently tracks the latest release from its configured provider.
For production builds, pin a reviewed release tag and archive checksum.
Review the upstream source, patches, build flags, and licence before redistribution.
Keep the corresponding source and licence notices with every distributed APK.

The PRoot package is not currently included in the Git repository.
Generated binaries remain outside version control.
No APK build or Android device test is claimed.

## Linux root filesystem

A rootfs archive is imported into app-private storage.
The Rust importer stages extraction before replacing an existing installation.
It rejects path traversal and special device entries.
It limits extraction to 200,000 entries and 2 GiB expanded data.
It preserves the previous rootfs if extraction or activation fails.

## Execution status

The native launcher deliberately refuses to start PRoot.
The app still needs an isolated Android service and descriptor-based transfer.
Do not enable imported application execution inside the main app process.
