# Security model and build isolation

## Current protection

The build worker fails closed and launches no imported executable.
It does not run Cargo, rustc, linkers, build scripts, or procedural macros.
This avoids executing untrusted repository code under the main app UID.

## Required design before enabling builds

1. Add a non-exported Android Service with `android:isolatedProcess="true"`.
2. Keep the isolated service free of broad app-private file access.
3. Transfer one bounded source archive through a read-only file descriptor.
4. Transfer build output and logs through separate scoped descriptors.
5. Verify archive paths and reject traversal, symlinks, device nodes, and oversized files.
6. Extract into service-owned temporary storage with strict disk quotas.
7. Use a trusted, pinned Linux ARM64 toolchain and matching sysroot.
8. Disable network access for builds unless a reviewed dependency proxy is used.
9. Limit wall time, CPU time, memory, process count, file size, and log output.
10. Kill the full process tree when a build ends or exceeds its limits.
11. Validate output files before copying them back to the main app.
12. Add tests for malicious build scripts, archive traversal, resource exhaustion,
    process cleanup, descriptor handling, and malformed compiler output.

## Important limitations

An isolated Android service runs under a separate UID with no permissions of its own.
It cannot read the app's private project directory by pathname.
Use narrowly scoped file descriptors for every input and output.

A separate UID improves process isolation. It does not make PRoot a kernel sandbox.
PRoot provides userspace compatibility and must not be described as a strong
security boundary against hostile native applications.

Native Linux ARM64 tools require a compatible Linux userspace and sysroot.
Android/Bionic executables are not interchangeable with Linux/glibc executables.
Wasmi runs WebAssembly modules. It does not execute native Linux ELF binaries.

## Current release status

Native imported-project builds are disabled.
Do not remove the fail-closed gate until the isolated service and tests exist.
