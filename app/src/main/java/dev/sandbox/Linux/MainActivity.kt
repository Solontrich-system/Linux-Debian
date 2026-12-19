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
    private lateinit var command: EditText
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
            status.text = "Importing Debian 13 rootfs files..."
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
                        status.text = if (result.startsWith("Debian rootfs imported")) "Debian 13 rootfs files ready" else "Import failed"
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
        rootfsPath = File(filesDir, "rootfs")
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
            text = "Application sandbox ready · no full Debian download required"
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

        command = EditText(this).apply {
            hint = "Linux executable, e.g. /usr/bin/uname"
            setSingleLine(true)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8495AA.toInt())
            setText("/usr/bin/uname")
        }
        page.addView(command)

        page.addView(makeButton("Import Debian 13 ARM64 files (.tar.gz)") {
            pickRootfsArchive.launch(arrayOf("application/gzip", "application/x-gzip", "application/octet-stream", "application/x-tar"))
        })
        page.addView(makeButton("Check bundled Linux runtime") {
            val message = when {
                !prootPath.isFile -> "PRoot executable is missing from the APK native libraries."
                !loaderPath.isFile -> "PRoot ARM64 loader is missing from the APK native libraries."
                else -> "Bundled Android ARM64 PRoot runtime found."
            }
            append(message)
        })
        page.addView(makeButton("Check Debian installation") {
            val result = LinuxBridge.checkRootfs(rootfsPath.absolutePath)
            append(result)
            status.text = if (result.startsWith("Rootfs ready")) "Debian 13 ARM64 ready" else "Debian not ready"
        })
        page.addView(makeButton("Run Debian ARM64 test (uname -m)") {
            status.text = "Testing Debian ARM64 execution..."
            Thread {
                val result = LinuxBridge.testUname(prootPath.absolutePath, rootfsPath.absolutePath)
                runOnUiThread {
                    append(result)
                    status.text = if (result.startsWith("PASS:")) "Debian ARM64 test passed" else "Debian ARM64 test failed"
                }
            }.start()
        })
        page.addView(makeButton("Start application") {
            val result = LinuxBridge.start(prootPath.absolutePath, rootfsPath.absolutePath, command.text.toString().trim())
            append(result)
            status.text = if (result.startsWith("Started")) "Process started" else "Launch failed"
        })
        page.addView(makeButton("Stop application") {
            append(LinuxBridge.stop())
            status.text = "Stopped"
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
