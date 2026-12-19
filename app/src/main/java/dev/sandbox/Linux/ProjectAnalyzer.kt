package dev.sandbox.linux

import java.io.File

/** Static manifest inspection only. It does not run repository build scripts. */
object ProjectAnalyzer {
    fun analyse(root: File): String {
        val files = root.walkTopDown().filter { it.isFile && it.relativeTo(root).path.split(File.separator).size <= 5 }.toList()
        fun has(name: String) = files.any { it.name.equals(name, ignoreCase = true) }
        fun read(name: String) = files.firstOrNull { it.name.equals(name, true) }?.takeIf { it.length() < 512_000 }?.readText().orEmpty()
        val cargo = read("Cargo.toml")
        val cmake = has("CMakeLists.txt")
        val make = has("Makefile")
        val gradle = has("build.gradle") || has("build.gradle.kts")
        val packageJson = has("package.json")
        val goMod = has("go.mod")
        val wasm = files.any { it.extension.equals("wasm", true) }
        val rust = cargo.isNotBlank()
        val ccpp = cmake || make || files.any { it.extension in listOf("c", "h", "cpp", "cc", "cxx") }
        val languages = buildList {
            if (rust) add("Rust")
            if (ccpp) add("C/C++")
            if (gradle) add("Android/Gradle")
            if (packageJson) add("Node.js")
            if (goMod) add("Go")
            if (wasm) add("WebAssembly binary")
        }.ifEmpty { listOf("Unknown or mixed project") }
        val dependencyLines = if (rust) cargo.lineSequence().filter { line ->
            line.trimStart().startsWith("[dependencies") || line.trimStart().startsWith("[build-dependencies") ||
                Regex("^[A-Za-z0-9_-]+\\s*=").containsMatchIn(line)
        }.take(35).toList() else emptyList()
        val status = when {
            wasm -> "WASM candidate: validate imports and WASI support before execution."
            rust -> "Rust source found: ARM64 build candidate. A compatible Rust toolchain is still required."
            ccpp -> "C/C++ source found: inspect native libraries and cross-compilation requirements."
            gradle -> "Gradle project found: inspect Android SDK and plugin requirements."
            else -> "Manual compatibility review required. No supported build manifest was detected."
        }
        return buildString {
            appendLine("Detected: ${languages.joinToString()}")
            appendLine("Files inspected: ${files.size}")
            appendLine("Build manifests: ${listOfNotNull(if (rust) "Cargo.toml" else null, if (cmake) "CMakeLists.txt" else null, if (make) "Makefile" else null, if (gradle) "Gradle" else null, if (packageJson) "package.json" else null, if (goMod) "go.mod" else null).ifEmpty { listOf("None detected") }.joinToString()}")
            appendLine("Assessment: $status")
            if (dependencyLines.isNotEmpty()) {
                appendLine("Cargo dependency declarations:")
                dependencyLines.forEach { appendLine("  $it") }
            }
            appendLine("Security: source was inspected, not built or executed.")
            append("Next: resolve dependencies, build for Android ARM64, then test inside an isolated runtime.")
        }
    }
}
