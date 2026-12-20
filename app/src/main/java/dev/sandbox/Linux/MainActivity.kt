package dev.sandbox.linux

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var repositoryUrl: EditText
    private lateinit var log: TextView
    private lateinit var rootfsPath: File
    private lateinit var prootPath: File
    private lateinit var loaderPath: File
    private lateinit var loader32Path: File

    private val pickRootfsArchive = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            status.text = "Importing ARM64 Linux rootfs files..."
            Thread {
                try {
                    val archive = File(cacheDir, "debian-rootfs-import.tar.gz")
                    contentResolver.openInputStream(uri)?.use { input ->
                        archive.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw IllegalStateException("Unable to read selected archive")
                    val result = LinuxBridge.importRootfs(archive.absolutePath, rootfsPath.absolutePath)
                    archive.delete()
                    runOnUiThread {
                        append(result)
                        status.text = if (result.startsWith("Debian rootfs imported")) "ARM64 Linux rootfs files ready" else "Import failed"
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        append("Rootfs import error: ${e.message}")
                        status.text = "Import failed"
                    }
                }
            }.start()
        }
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val debianDrive = DebianDrive(this)
        val driveStatus = debianDrive.create()
        rootfsPath = debianDrive.rootfs
        // Android 10+ restricts exec from ordinary app data directories.
        // Native libraries are extracted into nativeLibraryDir and remain executable.
        prootPath = File(applicationInfo.nativeLibraryDir, "libproot.so")
        loaderPath = File(applicationInfo.nativeLibraryDir, "libproot-loader.so")
        loader32Path = File(applicationInfo.nativeLibraryDir, "libproot-loader32.so")

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 24)
            setBackgroundColor(0xFF101722.toInt())
        }
        page.addView(TextView(this).apply {
            text = "LINUX SANDBOX"
            textSize = 21f
            setTextColor(0xFFFFFFFF.toInt())
        })

        status = TextView(this).apply {
            text = "Debian Drive ready · ${formatBytes(driveStatus.availableBytes)} free"
            textSize = 13f
            setTextColor(0xFF9FB0C4.toInt())
            setPadding(0, 12, 0, 18)
        }
        page.addView(status)

        val window = TextView(this).apply {
            text = "APPLICATION WINDOW\n\nImport a GitHub repository to inspect its source and dependencies.\nBuild and isolated execution are separate milestones."
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(0xFF233246.toInt())
            setBackgroundColor(0xFFEAF0F7.toInt())
            setPadding(20, 36, 20, 36)
        }
        page.addView(window, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        repositoryUrl = EditText(this).apply {
            hint = "GitHub repository URL"
            setSingleLine(true)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8495AA.toInt())
        }
        page.addView(repositoryUrl)
        page.addView(makeButton("Import GitHub application source") {
            val address = repositoryUrl.text.toString().trim()
            if (address.isBlank()) {
                append("Enter a public GitHub repository URL first.")
            } else {
                status.text = "Downloading and analysing source..."
                Thread {
                    try {
                        val result = RepositoryImporter(this).import(address)
                        runOnUiThread {
                            append(result.report)
                            status.text = "Source imported · compatibility report ready"
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            append("Repository import failed: ${e.message}")
                            status.text = "Repository import failed"
                        }
                    }
                }.start()
            }
        })

        page.addView(makeButton("Prepare Rust ARM64 build plan") {
            val importedRoot = File(filesDir, "imported-apps")
            val project = importedRoot.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.lastModified() }
            if (project == null) {
                append("Import a GitHub Rust repository first.")
            } else {
                try {
                    val plan = RustBuildPipeline(this).prepare(project)
                    append(plan.render())
                    status.text = if (plan.blockers.isEmpty()) "Rust build plan ready" else "Rust build plan has blockers"
                } catch (e: Exception) {
                    append("Rust build planning failed: ${e.message}")
                    status.text = "Build planning failed"
                }
            }
        })

        page.addView(makeButton("Check bundled Rust Linux toolchain") {
            val toolchain = BuildWorker(this).inspectToolchain()
            if (toolchain.ready) {
                append("Toolchain files detected. Linux ARM64 build prerequisites are present.")
                status.text = "Toolchain ready"
            } else {
                append("Toolchain is incomplete:\n- ${toolchain.missing.joinToString("\n- ")}")
                status.text = "Toolchain missing"
            }
        })

        page.addView(makeButton("Build imported Rust application") {
            val importedRoot = File(filesDir, "imported-apps")
            val project = importedRoot.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.lastModified() }
            if (project == null) {
                append("Import a Rust repository first.")
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Trust and build this source?")
                    .setMessage("Cargo build scripts and procedural macros execute repository code. The worker shares this app's Android UID. Continue only with source you trust.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Build trusted source") { _, _ ->
                        status.text = "Building ARM64 application..."
                        Thread {
                            try {
                                val result = BuildWorker(this).build(project, userApprovedUntrustedCode = true)
                                runOnUiThread {
                                    append(result.output)
                                    status.text = if (result.success) "Build completed" else "Build failed"
                                }
                            } catch (e: Exception) {
                                runOnUiThread {
                                    append("Build worker stopped: ${e.message}")
                                    status.text = "Build unavailable"
                                }
                            }
                        }.start()
                    }
                    .show()
            }
        })

        page.addView(makeButton("Check bundled PRoot runtime package") {
            val missing = buildList {
                if (!prootPath.isFile || !prootPath.canExecute()) add("libproot.so")
                if (!loaderPath.isFile || !loaderPath.canExecute()) add("libproot-loader.so")
            }
            if (missing.isEmpty()) {
                append("PRoot ARM64 executable and loader found in nativeLibraryDir.")
                append("Execution remains disabled until isolated-service integration.")
                status.text = "PRoot package found · launch disabled"
            } else {
                append("PRoot package incomplete. Missing: ${missing.joinToString()}")
                append("Run scripts/fetch-proot-android.py on your build machine.")
                status.text = "PRoot runtime files missing"
            }
        })

        page.addView(makeButton("Inspect Debian virtual drive") {
            try {
                val drive = DebianDrive(this).inspect()
                append("Debian Drive: ${if (drive.ready) "ready" else "incomplete"}")
                append("Location: ${drive.root.absolutePath}")
                append("Used: ${formatBytes(drive.usedBytes)}")
                append("Android storage available: ${formatBytes(drive.availableBytes)}")
                append("Configured drive limit: ${formatBytes(drive.configuredLimitBytes)}")
                append("The drive uses app-private storage. It is not a separate disk partition.")
                status.text = if (drive.ready) "Debian Drive ready" else "Debian Drive incomplete"
            } catch (e: Exception) {
                append("Drive check failed: ${e.message}")
                status.text = "Drive check failed"
            }
        })

        page.addView(makeButton("Check Debian installation") {
            val result = LinuxBridge.checkRootfs(rootfsPath.absolutePath)
            append(result)
            status.text = if (result.startsWith("Rootfs ready")) "Linux rootfs ready" else "Linux rootfs not ready"
        })

        page.addView(TextView(this).apply {
            text = "Linux application launch is disabled. The next milestone adds an isolated Android service."
            textSize = 13f
            setTextColor(0xFFFFC66D.toInt())
            setPadding(4, 12, 4, 12)
        })

        log = TextView(this).apply {
            text = "Setup log"
            textSize = 12f
            setTextColor(0xFFB9C7D8.toInt())
            setPadding(0, 12, 0, 0)
        }
        append(LinuxBridge.init())
        page.addView(ScrollView(this).apply { addView(log) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150))
        setContentView(page)
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format("%.1f MB", mb)
        return String.format("%.2f GB", mb / 1024.0)
    }

    private fun makeButton(label: String, action: () -> Unit): Button =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun append(message: String) {
        log.append("\n$message")
    }

    override fun onDestroy() {
        LinuxBridge.stop()
        super.onDestroy()
    }
}
