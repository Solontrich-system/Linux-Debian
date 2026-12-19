package dev.sandbox.linux

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs an explicitly approved, offline Cargo build using an APK-packaged toolchain.
 * This worker limits runtime and output. It shares the app UID, so it is not a
 * security boundary against hostile build scripts. Never auto-run imported code.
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
        val native = File(context.applicationInfo.nativeLibraryDir)
        val cargo = File(native, "libcargo.so")
        val rustc = File(native, "librustc.so")
        val linker = File(native, "libaarch64-linux-gnu-gcc.so")
        val sysroot = File(context.filesDir, "toolchains/linux-aarch64/sysroot")
        val missing = buildList {
            if (!cargo.canExecute()) add("Cargo executable missing from APK native libraries")
            if (!rustc.canExecute()) add("rustc executable missing from APK native libraries")
            if (!linker.canExecute()) add("Linux ARM64 linker missing from APK native libraries")
            if (!File(sysroot, "lib").isDirectory && !File(sysroot, "usr/lib").isDirectory) {
                add("Linux ARM64 sysroot missing")
            }
        }
        return Toolchain(cargo, rustc, linker, sysroot, missing.isEmpty(), missing)
    }

    fun build(projectDirectory: File, userApprovedUntrustedCode: Boolean): Result {
        require(userApprovedUntrustedCode) { "Build cancelled. Explicit source trust is required." }
        val project = projectDirectory.canonicalFile
        require(project.isDirectory) { "Project directory is missing." }
        val manifest = File(project, "Cargo.toml")
        require(manifest.isFile) { "Cargo.toml is missing from the project root." }

        val toolchain = inspectToolchain()
        require(toolchain.ready) { toolchain.missing.joinToString("; ") }
        val vendor = File(project, "vendor")
        val cargoConfig = File(project, ".cargo/config.toml")
        require(vendor.isDirectory && cargoConfig.isFile &&
            cargoConfig.readText().contains("directory") && cargoConfig.readText().contains("vendor")) {
            "Offline vendor directory and Cargo source replacement are required before building."
        }

        val output = File(context.filesDir, "build-logs").apply { mkdirs() }
        val command = listOf(
            toolchain.cargo.absolutePath,
            "build", "--release", "--frozen", "--target", "aarch64-unknown-linux-gnu"
        )
        val process = ProcessBuilder(command)
            .directory(project)
            .redirectErrorStream(true)
            .apply {
                environment().clear()
                environment()["HOME"] = context.filesDir.absolutePath
                environment()["CARGO_HOME"] = File(context.filesDir, "cargo-home").absolutePath
                environment()["RUSTC"] = toolchain.rustc.absolutePath
                environment()["CC_aarch64_unknown_linux_gnu"] = toolchain.linker.absolutePath
                environment()["CARGO_TARGET_AARCH64_UNKNOWN_LINUX_GNU_LINKER"] = toolchain.linker.absolutePath
                environment()["SYSROOT"] = toolchain.sysroot.absolutePath
                environment()["PATH"] = context.applicationInfo.nativeLibraryDir
            }
            .start()

        val captured = StringBuilder()
        val reader = Thread {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    synchronized(captured) {
                        if (captured.length < 512_000) captured.appendLine(line)
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        val finished = process.waitFor(20, TimeUnit.MINUTES)
        if (!finished) {
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
        }
        reader.join(2_000)
        val exit = if (finished) process.exitValue() else null
        val resultText = synchronized(captured) {
            captured.toString() + if (finished) "\nExit code: $exit" else "\nBuild stopped: 20-minute limit reached."
        }
        File(output, "${project.name.take(64)}-latest.log").writeText(resultText)
        return Result(finished && exit == 0, exit, resultText)
    }
}
