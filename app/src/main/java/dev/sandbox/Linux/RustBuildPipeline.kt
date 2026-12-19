package dev.sandbox.linux

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Creates a conservative ARM64 Linux build plan from Cargo.toml.
 * It never invokes Cargo, rustc, build.rs, proc-macros, or dependency scripts.
 */
class RustBuildPipeline(private val context: Context) {
    data class Plan(
        val packageName: String,
        val version: String,
        val manifest: File,
        val target: String,
        val artifactDirectory: File,
        val dependencies: List<String>,
        val blockers: List<String>,
        val warnings: List<String>,
        val toolchainReady: Boolean
    ) {
        fun render(): String = buildString {
            appendLine("Rust ARM64 build plan")
            appendLine("Package: $packageName $version")
            appendLine("Target: $target")
            appendLine("Manifest: ${manifest.absolutePath}")
            appendLine("Output: ${artifactDirectory.absolutePath}")
            appendLine("Dependencies (${dependencies.size}): ${dependencies.joinToString().ifBlank { "none detected" }}")
            appendLine("Toolchain files: ${if (toolchainReady) "present" else "missing"}")
            if (warnings.isNotEmpty()) {
                appendLine("Warnings:")
                warnings.forEach { appendLine("- $it") }
            }
            if (blockers.isNotEmpty()) {
                appendLine("Build blockers:")
                blockers.forEach { appendLine("- $it") }
            }
            appendLine("Execution: not started. Imported build scripts remain untrusted.")
        }
    }

    fun prepare(projectDirectory: File): Plan {
        val root = projectDirectory.canonicalFile
        require(root.isDirectory) { "Imported project directory is missing." }
        val manifest = findManifest(root)
            ?: error("No Cargo.toml package manifest was found in the imported repository.")
        val text = manifest.readText()
        val packageSection = section(text, "package")
        val packageName = value(packageSection, "name")
            ?: error("Cargo.toml has no [package] name. Workspace-only builds need member selection first.")
        val version = value(packageSection, "version") ?: "unspecified"
        val dependencies = dependencyNames(text)
        val warnings = mutableListOf<String>()
        val blockers = mutableListOf<String>()

        if (File(manifest.parentFile, "build.rs").exists()) {
            warnings += "build.rs exists. It executes code during compilation and needs isolated build execution."
        }
        if (Regex("(?m)^\\s*\\[build-dependencies\\]").containsMatchIn(text)) {
            warnings += "Build dependencies were declared. Their procedural code needs review."
        }
        if (Regex("(?m)^\\s*\\[workspace\\]").containsMatchIn(text)) {
            warnings += "Workspace manifest detected. This plan selects one package only."
        }
        if (Regex("(?m)^\\s*git\\s*=").containsMatchIn(text)) {
            warnings += "Git dependencies detected. They need pinned revisions and source review."
        }
        if (!File(manifest.parentFile, "src/main.rs").exists() &&
            !File(manifest.parentFile, "src/lib.rs").exists() &&
            !File(manifest.parentFile, "src/bin").isDirectory) {
            blockers += "No conventional Rust source target was found under src/."
        }
        if (dependencies.isNotEmpty()) {
            warnings += "Crate dependencies need a resolved, reviewed vendor directory before offline compilation."
        }
        warnings += "aarch64-unknown-linux-gnu output needs a matching Linux ARM64 linker and sysroot."
        warnings += "Android ARM64 binaries and Linux ARM64 binaries are different targets."
        warnings += "PRoot is userspace compatibility, not a strong security boundary."

        val toolchain = BuildWorker(context).inspectToolchain()
        val toolchainReady = toolchain.ready
        blockers += toolchain.missing
        if (!File(root, "vendor").isDirectory) {
            blockers += "Offline vendor directory is missing. Dependency resolution must happen before builds."
        }
        warnings += "Build worker requires explicit approval because Cargo build scripts execute repository code."
        warnings += "The worker runs under the app UID. It limits time and output, but does not isolate hostile code."

        val output = File(context.filesDir, "built-apps/${safeName(packageName)}")
        output.mkdirs()
        val plan = Plan(
            packageName, version, manifest, "aarch64-unknown-linux-gnu", output,
            dependencies, blockers, warnings, toolchainReady
        )
        savePlan(plan)
        return plan
    }

    private fun savePlan(plan: Plan) {
        val json = JSONObject()
            .put("package", plan.packageName)
            .put("version", plan.version)
            .put("manifest", plan.manifest.absolutePath)
            .put("target", plan.target)
            .put("artifact_directory", plan.artifactDirectory.absolutePath)
            .put("dependencies", JSONArray(plan.dependencies))
            .put("blockers", JSONArray(plan.blockers))
            .put("warnings", JSONArray(plan.warnings))
            .put("toolchain_ready", plan.toolchainReady)
            .put("execution_started", false)
        val directory = File(context.filesDir, "build-plans").apply { mkdirs() }
        File(directory, "${safeName(plan.packageName)}.json").writeText(json.toString(2))
    }

    private fun findManifest(root: File): File? {
        val direct = File(root, "Cargo.toml")
        if (direct.isFile && value(section(direct.readText(), "package"), "name") != null) return direct
        return root.walkTopDown().maxDepth(4)
            .firstOrNull { it.isFile && it.name == "Cargo.toml" &&
                value(section(runCatching { it.readText() }.getOrDefault(""), "package"), "name") != null }
    }

    private fun section(toml: String, name: String): String {
        val lines = toml.lines()
        val start = lines.indexOfFirst { it.trim() == "[$name]" }
        if (start < 0) return ""
        return lines.drop(start + 1).takeWhile { !it.trim().startsWith("[") }.joinToString("\n")
    }

    private fun value(section: String, key: String): String? {
        val match = Regex("(?m)^\\s*${Regex.escape(key)}\\s*=\\s*[\"']([^\"']+)[\"']").find(section)
        return match?.groupValues?.get(1)
    }

    private fun dependencyNames(toml: String): List<String> {
        val result = linkedSetOf<String>()
        var inDependencies = false
        for (line in toml.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("[")) {
                inDependencies = trimmed == "[dependencies]" ||
                    trimmed == "[dev-dependencies]" || trimmed == "[build-dependencies]" ||
                    (trimmed.startsWith("[target.") && trimmed.endsWith(".dependencies]"))
                continue
            }
            if (inDependencies) {
                val name = Regex("^([A-Za-z0-9_-]+)\\s*=").find(trimmed)?.groupValues?.get(1)
                if (name != null) result += name
            }
        }
        return result.toList().sorted()
    }

    private fun safeName(value: String) = value.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)
}
