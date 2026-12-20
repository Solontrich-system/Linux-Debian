package dev.sandbox.linux

import android.content.Context
import android.os.StatFs
import java.io.File
import java.util.Properties

/**
 * App-private virtual storage for one Debian ARM64 installation.
 *
 * This is a managed directory, not a partition or loop-mounted disk image.
 * Android controls its physical storage and free-space reporting.
 */
class DebianDrive(context: Context) {
    data class Status(
        val ready: Boolean,
        val root: File,
        val rootfs: File,
        val apps: File,
        val downloads: File,
        val usedBytes: Long,
        val availableBytes: Long,
        val configuredLimitBytes: Long
    )

    companion object {
        const val DEFAULT_LIMIT_BYTES = 2L * 1024L * 1024L * 1024L
        private const val DRIVE_NAME = "debian-arm64"
    }

    private val appContext = context.applicationContext
    val root = File(appContext.filesDir, "drives/$DRIVE_NAME")
    val rootfs = File(root, "rootfs")
    val apps = File(root, "apps")
    val downloads = File(root, "downloads")
    val cache = File(root, "cache")
    private val metadata = File(root, "drive.properties")

    @Synchronized
    fun create(): Status {
        listOf(root, rootfs, apps, downloads, cache).forEach { directory ->
            if (!directory.exists() && !directory.mkdirs()) {
                throw IllegalStateException("Unable to create drive folder: ${directory.name}")
            }
            if (!directory.isDirectory) {
                throw IllegalStateException("Drive path is not a directory: ${directory.name}")
            }
        }

        if (!metadata.exists()) {
            val properties = Properties().apply {
                setProperty("name", "Debian ARM64")
                setProperty("format", "directory-v1")
                setProperty("architecture", "aarch64")
                setProperty("distribution", "Debian 13")
                setProperty("limit_bytes", DEFAULT_LIMIT_BYTES.toString())
            }
            metadata.outputStream().use { properties.store(it, "Linux Sandbox virtual drive") }
        }
        return inspect()
    }

    @Synchronized
    fun inspect(): Status {
        val properties = Properties()
        if (metadata.isFile) metadata.inputStream().use { properties.load(it) }
        val limit = properties.getProperty("limit_bytes")
            ?.toLongOrNull()?.coerceAtLeast(1L) ?: DEFAULT_LIMIT_BYTES
        val used = directorySize(root)
        val stat = StatFs(appContext.filesDir.absolutePath)
        return Status(
            ready = root.isDirectory && rootfs.isDirectory && apps.isDirectory &&
                downloads.isDirectory && metadata.isFile,
            root = root,
            rootfs = rootfs,
            apps = apps,
            downloads = downloads,
            usedBytes = used,
            availableBytes = stat.availableBytes,
            configuredLimitBytes = limit
        )
    }

    private fun directorySize(directory: File): Long {
        if (!directory.exists()) return 0L
        if (directory.isFile) return directory.length()
        return directory.listFiles()?.sumOf { child -> directorySize(child) } ?: 0L
    }
}
