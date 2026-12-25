package com.core.nativeplugin

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Stores a user-downloaded krkrwgpu3 kernel separately from the APK-bundled runtime pack.
 * Switching only toggles an activation marker, so the bundled kernel stays untouched as a fallback.
 */
object KrkrWgpu3KernelStore {
    private const val TAG = "KrkrWgpu3KernelStore"
    private const val DIRECTORY = "krkrwgpu3_downloaded"
    private const val LIBRARY = "libkrkrwgpu3.so"
    private const val META = "kernel.properties"
    private const val ACTIVE = "active"
    private val RELEASE_PATTERN = Regex("native-arm64-[0-9a-f]{7}-[0-9]+")
    private val SHA256_PATTERN = Regex("[0-9a-f]{64}")

    data class Kernel(
        val release: String,
        val sha256: String,
        val active: Boolean,
        val local: Boolean = false,
    )

    private fun dir(context: Context): File =
        File(File(context.applicationContext.filesDir, "engine_runtime"), DIRECTORY)

    fun libraryFile(context: Context): File = File(dir(context), LIBRARY)

    /** Currently active downloaded kernel, or null when the bundled kernel should be used. */
    fun active(context: Context): Kernel? {
        val directory = dir(context)
        if (!File(directory, ACTIVE).isFile) return null
        val kernel = readMeta(directory) ?: return null
        if (!File(directory, LIBRARY).isFile) return null
        return kernel.copy(active = true)
    }

    /** Downloaded kernel retained on disk, whether active or switched back to bundled. */
    fun installed(context: Context): Kernel? {
        val directory = dir(context)
        val kernel = readMeta(directory) ?: return null
        if (!File(directory, LIBRARY).isFile) return null
        return kernel.copy(active = File(directory, ACTIVE).isFile)
    }

    fun digestMatches(file: File, expected: String): Boolean = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) } == expected
    } catch (_: IOException) {
        false
    }

    /** Marks an already verified downloaded kernel as active without touching the bundled pack. */
    fun activate(context: Context, release: String, sha256: String): Boolean {
        val directory = dir(context)
        val kernel = readMeta(directory) ?: return false
        if (kernel.local || kernel.release != release || kernel.sha256 != sha256) return false
        if (!File(directory, LIBRARY).isFile) return false
        return try {
            File(directory, ACTIVE).writeText("")
            true
        } catch (e: IOException) {
            Log.w(TAG, "Cannot activate downloaded krkrwgpu3 kernel", e)
            false
        }
    }

    fun useBundled(context: Context): Boolean = try {
        Files.deleteIfExists(File(dir(context), ACTIVE).toPath())
        true
    } catch (e: IOException) {
        Log.w(TAG, "Cannot switch krkrwgpu3 back to bundled kernel", e)
        false
    }

    /** Installs a verified copy and activates it; the bundled kernel is never modified. */
    fun installDownloaded(context: Context, release: String, sha256: String, source: File) {
        require(RELEASE_PATTERN.matches(release)) { "Invalid krkrwgpu3 release: $release" }
        require(SHA256_PATTERN.matches(sha256)) { "Invalid krkrwgpu3 SHA-256: $sha256" }
        if (!source.isFile) throw IOException("Missing downloaded krkrwgpu3 library")
        install(
            context = context,
            source = source,
            verifySha256 = sha256,
            metaText = "release=$release\nsha256=$sha256\n",
        )
    }

    /** Imports a user-picked library as-is (no content or digest validation) and activates it. */
    fun installLocal(context: Context, displayName: String, source: File) {
        if (!source.isFile) throw IOException("Missing local krkrwgpu3 library")
        val name = displayName.replace('\n', ' ').replace('\r', ' ').trim().take(200)
            .ifBlank { LIBRARY }
        install(
            context = context,
            source = source,
            verifySha256 = null,
            metaText = "source=local\nname=$name\n",
        )
    }

    private fun install(
        context: Context,
        source: File,
        verifySha256: String?,
        metaText: String,
    ) {
        val directory = dir(context)
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Cannot create krkrwgpu3 kernel directory: $directory")
        }
        val active = File(directory, ACTIVE)
        val target = File(directory, LIBRARY)
        val meta = File(directory, META)
        val staging = File.createTempFile("libkrkrwgpu3.", ".tmp", directory)
        val metaTemp = try {
            File.createTempFile("kernel.", ".tmp", directory)
        } catch (e: IOException) {
            runCatching { Files.deleteIfExists(staging.toPath()) }
            throw e
        }
        var deactivated = false
        try {
            source.inputStream().use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            }
            if (verifySha256 != null && !digestMatches(staging, verifySha256)) {
                throw IOException("Downloaded krkrwgpu3 SHA-256 mismatch")
            }
            staging.setReadable(true, true)
            staging.setExecutable(false, false)
            staging.setWritable(false, false)
            // Prepare everything before dropping the previous activation marker.
            metaTemp.writeText(metaText)
            Files.deleteIfExists(active.toPath())
            deactivated = true
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            Files.move(metaTemp.toPath(), meta.toPath(), StandardCopyOption.REPLACE_EXISTING)
            Files.write(active.toPath(), ByteArray(0))
        } catch (e: IOException) {
            if (deactivated) runCatching { Files.deleteIfExists(active.toPath()) }
            throw e
        } finally {
            runCatching { Files.deleteIfExists(staging.toPath()) }
            runCatching { Files.deleteIfExists(metaTemp.toPath()) }
        }
    }

    private fun readMeta(directory: File): Kernel? {
        val meta = File(directory, META)
        if (!meta.isFile) return null
        val values = HashMap<String, String>()
        return try {
            meta.readLines().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val separator = line.indexOf('=')
                if (separator <= 0) return null
                val key = line.substring(0, separator)
                if (values.put(key, line.substring(separator + 1)) != null) return null
            }
            if (values["source"] == "local") {
                if (values.size != 2) return null
                val name = values["name"]?.takeIf { it.isNotBlank() } ?: return null
                return Kernel(name, "", active = false, local = true)
            }
            if (values.containsKey("source")) return null
            val release = values["release"] ?: return null
            val sha = values["sha256"] ?: return null
            if (values.size != 2 || !RELEASE_PATTERN.matches(release) || !SHA256_PATTERN.matches(sha)) {
                return null
            }
            Kernel(release, sha, active = false)
        } catch (_: IOException) {
            null
        }
    }
}
