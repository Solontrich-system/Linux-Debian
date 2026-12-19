package dev.sandbox.linux

import android.content.Context
import java.io.File

/**
 * Fail-closed build gate.
 *
 * Imported Cargo projects contain executable build scripts and procedural macros.
 * This app-UID implementation must never execute those files.
 *
 * Native builds stay disabled until an isolated worker accepts only scoped input
 * and output file descriptors, with resource limits enforced outside this class.
 */
class BuildWorker(private val context: Context) {
    data class Result(val success: Boolean, val exitCode: Int?, val output: String)

    data class Toolchain(
        val cargo: File,
        val rustc: File,
        val linker: File,
        val sysroot: File,
        val ready: Boolean,
        val missing: List<String>
    )

    fun inspectToolchain(): Toolchain {
        val bin = File(context.filesDir, "toolchains/linux-aarch64/bin")
        val cargo = File(bin, "cargo")
        val rustc = File(bin, "rustc")
        val linker = File(bin, "aarch64-linux-gnu-gcc")
        val sysroot = File(context.filesDir, "toolchains/linux-aarch64/sysroot")

        val missing = buildList {
            if (!cargo.isFile || !cargo.canExecute()) {
                add("Linux ARM64 Cargo executable missing or not executable")
            }
            if (!rustc.isFile || !rustc.canExecute()) {
                add("Linux ARM64 rustc executable missing or not executable")
            }
            if (!linker.isFile || !linker.canExecute()) {
                add("Linux ARM64 GNU linker missing or not executable")
            }
            if (!File(sysroot, "lib").isDirectory &&
                !File(sysroot, "usr/lib").isDirectory) {
                add("Linux ARM64 sysroot missing")
            }
        }

        return Toolchain(cargo, rustc, linker, sysroot, missing.isEmpty(), missing)
    }

    /**
     * Deliberately refuses execution.
     *
     * User approval confirms intent. It does not make hostile build code safe.
     * A future isolated service must replace this gate before builds are enabled.
     */
    fun build(projectDirectory: File, userApprovedUntrustedCode: Boolean): Result {
        if (!userApprovedUntrustedCode) {
            return Result(false, null, "Build cancelled. Explicit approval is required.")
        }

        val project = runCatching { projectDirectory.canonicalFile }.getOrNull()
            ?: return Result(false, null, "Project path is invalid.")

        if (!project.isDirectory || !File(project, "Cargo.toml").isFile) {
            return Result(false, null, "Project folder or Cargo.toml is missing.")
        }

        val toolchain = inspectToolchain()
        val details = if (toolchain.ready) {
            "Toolchain files exist, but execution remains disabled."
        } else {
            toolchain.missing.joinToString(separator = "\n")
        }

        return Result(
            success = false,
            exitCode = null,
            output = "Build blocked for safety. Imported build code is not executed " +
                "inside the main app process. $details"
        )
    }
}
