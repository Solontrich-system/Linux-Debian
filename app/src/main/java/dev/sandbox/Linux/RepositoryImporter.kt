package dev.sandbox.linux

import android.content.Context
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/** Downloads source archives from public GitHub repositories. Imported code is never executed here. */
class RepositoryImporter(private val context: Context) {
    data class Result(val directory: File, val report: String)

    fun import(urlText: String): Result {
        val match = Regex("github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)", RegexOption.IGNORE_CASE)
            .find(urlText.trim()) ?: error("Enter a GitHub repository URL, such as https://github.com/owner/project")
        val owner = match.groupValues[1]
        val repo = match.groupValues[2].removeSuffix(".git")
        require(owner != "." && repo != ".") { "Invalid GitHub repository URL" }

        val metadata = get("https://api.github.com/repos/$owner/$repo")
        val branch = JSONObject(metadata).optString("default_branch", "main")
        val safeName = "${owner}_${repo}".replace(Regex("[^A-Za-z0-9_.-]"), "_")
        val destination = File(context.filesDir, "imported-apps/$safeName")
        val staging = File(context.cacheDir, "${safeName}-source.zip")
        destination.deleteRecursively()
        destination.mkdirs()

        try {
            download("https://codeload.github.com/$owner/$repo/zip/refs/heads/$branch", staging)
            extractSafely(staging, destination)
        } finally {
            staging.delete()
        }
        val report = ProjectAnalyzer.analyse(destination)
        return Result(destination, "Imported $owner/$repo (branch: $branch)\nLocation: ${destination.absolutePath}\n\n$report")
    }

    private fun get(address: String): String {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Linux-Sandbox-Android")
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) error("GitHub returned HTTP $code: ${body.take(300)}")
            return body
        } finally { connection.disconnect() }
    }

    private fun download(address: String, output: File) {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 60000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Linux-Sandbox-Android")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("GitHub source download failed: HTTP $code")
            val limit = 100L * 1024L * 1024L
            if (connection.contentLengthLong > limit) error("Repository archive exceeds the 100 MB import limit")
            BufferedInputStream(connection.inputStream).use { input ->
                output.outputStream().use { out ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > limit) error("Repository archive exceeds the 100 MB import limit")
                        out.write(buffer, 0, count)
                    }
                }
            }
        } finally { connection.disconnect() }
    }

    private fun extractSafely(zipFile: File, destination: File) {
        val root = destination.canonicalFile
        ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
            var expandedBytes = 0L
            var entries = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                entries++
                require(entries <= 10000) { "Repository archive contains too many files" }
                val relative = entry.name.substringAfter('/', "")
                if (relative.isBlank()) { zip.closeEntry(); continue }
                val target = File(destination, relative).canonicalFile
                require(target.path == root.path || target.path.startsWith(root.path + File.separator)) {
                    "Repository archive contains an unsafe file path"
                }
                if (entry.isDirectory) target.mkdirs() else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { out ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            expandedBytes += count
                            require(expandedBytes <= 500L * 1024L * 1024L) { "Expanded repository exceeds the 500 MB import limit" }
                            out.write(buffer, 0, count)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
    }
}
