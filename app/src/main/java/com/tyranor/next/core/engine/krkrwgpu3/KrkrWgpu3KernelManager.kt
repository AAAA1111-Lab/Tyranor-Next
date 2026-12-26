package com.tyranor.next.core.engine.krkrwgpu3

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import com.core.nativeplugin.KrkrWgpu3KernelStore
import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import com.tyranor.next.core.net.MAX_JSON_CHARS
import com.tyranor.next.core.net.readTextCapped
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

data class KrkrWgpu3KernelRelease(
    val tag: String,
    val sha256: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

data class KrkrWgpu3KernelState(
    val release: String?,
    val sha256: String?,
    val local: Boolean = false,
)

enum class KrkrWgpu3KernelError {
    NETWORK,
    NO_RELEASES,
    DOWNLOAD_FAILED,
    CHECKSUM_MISMATCH,
    STORAGE,
    IMPORT_FAILED,
}

sealed interface KrkrWgpu3ReleasesResult {
    data class Success(val releases: List<KrkrWgpu3KernelRelease>) : KrkrWgpu3ReleasesResult
    data class Failed(val error: KrkrWgpu3KernelError) : KrkrWgpu3ReleasesResult
}

sealed interface KrkrWgpu3SwitchResult {
    data class Success(val release: String) : KrkrWgpu3SwitchResult
    data class Failed(val error: KrkrWgpu3KernelError) : KrkrWgpu3SwitchResult
}

sealed interface KrkrWgpu3ImportResult {
    data object Success : KrkrWgpu3ImportResult
    data class Failed(val error: KrkrWgpu3KernelError) : KrkrWgpu3ImportResult
}

sealed interface KrkrWgpu3DownloadStatus {
    data object Idle : KrkrWgpu3DownloadStatus
    data class Downloading(
        val release: KrkrWgpu3KernelRelease,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : KrkrWgpu3DownloadStatus
    data class Completed(val release: String) : KrkrWgpu3DownloadStatus
    data class Failed(val release: String, val error: KrkrWgpu3KernelError) : KrkrWgpu3DownloadStatus
}

/**
 * Lists the latest three krkrwgpu3 releases and installs a user-selected kernel into the
 * downloaded-kernel directory. The APK-bundled kernel is never deleted.
 */
object KrkrWgpu3KernelManager {
    private const val TAG = "KrkrWgpu3Kernel"
    private const val RELEASES_API =
        "https://api.github.com/repos/SIRENA-Core/krkrwgpu3-android/releases?per_page=20"
    private const val LIBRARY_ASSET = "libkrkrwgpu3.so"
    private const val RELEASE_CACHE_MS = 30 * 60_000L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 8 * 1024
    private const val MIN_FREE_MARGIN_BYTES = 16L * 1024 * 1024
    private const val MAX_DOWNLOAD_BYTES = 256L * 1024 * 1024
    private const val MAX_RELEASES = 3
    private val TAG_PATTERN = Regex("native-arm64-[0-9a-f]{7}-[0-9]+")
    private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    private val DIGEST_PATTERN = Regex("sha256:([0-9a-fA-F]{64})")

    @Volatile
    private var cachedReleases: Pair<Long, List<KrkrWgpu3KernelRelease>>? = null
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadLock = Any()
    @Volatile
    private var downloadJob: Job? = null
    @Volatile
    private var activeDownloadConnection: HttpURLConnection? = null
    @Volatile
    private var importActive: Boolean = false
    private val _downloadStatus = MutableStateFlow<KrkrWgpu3DownloadStatus>(KrkrWgpu3DownloadStatus.Idle)
    val downloadStatus: StateFlow<KrkrWgpu3DownloadStatus> = _downloadStatus.asStateFlow()

    fun currentState(context: Context): KrkrWgpu3KernelState {
        val kernel = KrkrWgpu3KernelStore.active(context.applicationContext)
        return KrkrWgpu3KernelState(kernel?.release, kernel?.sha256, kernel?.local == true)
    }

    /** Starts a background download; leaving the page does not cancel it. */
    fun startDownload(context: Context, release: KrkrWgpu3KernelRelease) {
        val app = context.applicationContext
        synchronized(downloadLock) {
            if (downloadJob != null || importActive) return
            _downloadStatus.value = KrkrWgpu3DownloadStatus.Downloading(release, 0L, release.sizeBytes)
            val job = downloadScope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    val result = try {
                        downloadAndSwitch(app, release) { downloaded, total ->
                            synchronized(downloadLock) {
                                if (downloadJob === self && _downloadStatus.value.let {
                                        it is KrkrWgpu3DownloadStatus.Downloading &&
                                            it.release.tag == release.tag
                                    }
                                ) {
                                    _downloadStatus.value =
                                        KrkrWgpu3DownloadStatus.Downloading(release, downloaded, total)
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "Unexpected krkrwgpu3 kernel download failure", error)
                        AppDiagnostics.record(
                            AppDiagnosticOperation.UPDATE,
                            "KRKR_KERNEL_DOWNLOAD",
                            error = error,
                        )
                        KrkrWgpu3SwitchResult.Failed(KrkrWgpu3KernelError.DOWNLOAD_FAILED)
                    }
                    synchronized(downloadLock) {
                        if (downloadJob === self) {
                            _downloadStatus.value = when (result) {
                                is KrkrWgpu3SwitchResult.Success ->
                                    KrkrWgpu3DownloadStatus.Completed(result.release)
                                is KrkrWgpu3SwitchResult.Failed ->
                                    if (self?.isActive == true) {
                                        KrkrWgpu3DownloadStatus.Failed(release.tag, result.error)
                                    } else {
                                        _downloadStatus.value
                                    }
                            }
                        }
                    }
                } finally {
                    synchronized(downloadLock) {
                        if (downloadJob === self) downloadJob = null
                    }
                }
            }
            downloadJob = job
            job.start()
        }
    }

    fun cancelDownload() {
        synchronized(downloadLock) {
            val job = downloadJob ?: return
            _downloadStatus.value = KrkrWgpu3DownloadStatus.Idle
            job.cancel()
        }
        // Disconnect outside the lock so a stalled read unblocks immediately and temp cleanup runs.
        activeDownloadConnection?.disconnect()
    }

    fun clearFinishedStatus() {
        synchronized(downloadLock) {
            if (downloadJob?.isActive != true) {
                _downloadStatus.value = KrkrWgpu3DownloadStatus.Idle
            }
        }
    }

    suspend fun loadReleases(
        context: Context,
        forceRefresh: Boolean = false,
    ): KrkrWgpu3ReleasesResult = withContext(Dispatchers.IO) {
        val now = SystemClock.elapsedRealtime()
        if (!forceRefresh) {
            cachedReleases?.takeIf { now - it.first < RELEASE_CACHE_MS }?.let {
                return@withContext KrkrWgpu3ReleasesResult.Success(it.second)
            }
        }
        val raw = try {
            fetchReleasesJson()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Cannot fetch krkrwgpu3 releases", error)
            AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "KRKR_KERNEL_RELEASES", error = error)
            return@withContext KrkrWgpu3ReleasesResult.Failed(KrkrWgpu3KernelError.NETWORK)
        }
        if (raw == null) {
            return@withContext KrkrWgpu3ReleasesResult.Failed(KrkrWgpu3KernelError.NETWORK)
        }
        val releases = try {
            parseKernelReleases(raw)
        } catch (error: Exception) {
            Log.w(TAG, "Cannot parse krkrwgpu3 releases", error)
            AppDiagnostics.record(
                AppDiagnosticOperation.UPDATE,
                "KRKR_KERNEL_RELEASES",
                reason = "PARSE",
                error = error,
            )
            return@withContext KrkrWgpu3ReleasesResult.Failed(KrkrWgpu3KernelError.NETWORK)
        }
        if (releases.isEmpty()) {
            return@withContext KrkrWgpu3ReleasesResult.Failed(KrkrWgpu3KernelError.NO_RELEASES)
        }
        cachedReleases = now to releases
        KrkrWgpu3ReleasesResult.Success(releases)
    }

    suspend fun downloadAndSwitch(
        context: Context,
        release: KrkrWgpu3KernelRelease,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): KrkrWgpu3SwitchResult = withContext(Dispatchers.IO) {
        if (!TAG_PATTERN.matches(release.tag) ||
            !SHA256_PATTERN.matches(release.sha256) ||
            !release.downloadUrl.startsWith("https://")
        ) {
            return@withContext KrkrWgpu3SwitchResult.Failed(KrkrWgpu3KernelError.DOWNLOAD_FAILED)
        }
        val app = context.applicationContext
        val installed = KrkrWgpu3KernelStore.installed(app)
        val installedFile = KrkrWgpu3KernelStore.libraryFile(app)
        if (installed != null &&
            !installed.local &&
            installed.release == release.tag &&
            installed.sha256 == release.sha256 &&
            installedFile.isFile &&
            KrkrWgpu3KernelStore.digestMatches(installedFile, release.sha256)
        ) {
            return@withContext if (KrkrWgpu3KernelStore.activate(app, release.tag, release.sha256)) {
                KrkrWgpu3SwitchResult.Success(release.tag)
            } else {
                KrkrWgpu3SwitchResult.Failed(KrkrWgpu3KernelError.STORAGE)
            }
        }

        val downloadDir = File(app.cacheDir, "krkrwgpu3-kernel").apply { mkdirs() }
        if (release.sizeBytes > 0) {
            val available = runCatching { StatFs(downloadDir.absolutePath).availableBytes }.getOrNull()
            if (available != null && available < release.sizeBytes + MIN_FREE_MARGIN_BYTES) {
                return@withContext KrkrWgpu3SwitchResult.Failed(KrkrWgpu3KernelError.STORAGE)
            }
        }
        downloadDir.listFiles { file -> file.name.endsWith(".part") }?.forEach { it.delete() }
        val temp = try {
            File.createTempFile("krkrwgpu3_", ".part", downloadDir)
        } catch (error: Exception) {
            Log.w(TAG, "Cannot create krkrwgpu3 temp file", error)
            AppDiagnostics.record(
                AppDiagnosticOperation.UPDATE,
                "KRKR_KERNEL_DOWNLOAD",
                reason = "TEMP_FILE",
                error = error,
            )
            return@withContext KrkrWgpu3SwitchResult.Failed(KrkrWgpu3KernelError.STORAGE)
        }
        try {
            downloadTo(temp, release, onProgress)
            coroutineContext.ensureActive()
            if (!KrkrWgpu3KernelStore.digestMatches(temp, release.sha256)) {
                AppDiagnostics.record(
                    AppDiagnosticOperation.UPDATE,
                    "KRKR_KERNEL_DOWNLOAD",
                    reason = "CHECKSUM_MISMATCH",
                )
                return@withContext KrkrWgpu3SwitchResult.Failed(KrkrWgpu3KernelError.CHECKSUM_MISMATCH)
            }
            coroutineContext.ensureActive()
            try {
                KrkrWgpu3KernelStore.installDownloaded(app, release.tag, release.sha256, temp)
            } catch (error: Exception) {
                Log.w(TAG, "Cannot install downloaded krkrwgpu3 kernel", error)
                AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "KRKR_KERNEL_INSTALL", error = error)
                return@withContext KrkrWgpu3SwitchResult.Failed(KrkrWgpu3KernelError.STORAGE)
            }
            KrkrWgpu3SwitchResult.Success(release.tag)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // A disconnected read caused by cancelDownload must unwind as cancellation, not failure.
            coroutineContext.ensureActive()
            Log.w(TAG, "Cannot download krkrwgpu3 kernel ${release.tag}", error)
            AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "KRKR_KERNEL_DOWNLOAD", error = error)
            KrkrWgpu3SwitchResult.Failed(KrkrWgpu3KernelError.DOWNLOAD_FAILED)
        } finally {
            temp.delete()
        }
    }

    fun useBundled(context: Context): Boolean =
        KrkrWgpu3KernelStore.useBundled(context.applicationContext)

    /**
     * Copies the picked library as-is into the downloaded-kernel store and activates it.
     * No extension, ELF, host-contract or digest checks are performed.
     */
    suspend fun importLocalKernel(context: Context, uri: Uri): KrkrWgpu3ImportResult =
        withContext(Dispatchers.IO) {
            synchronized(downloadLock) {
                if (downloadJob != null || importActive) {
                    return@withContext KrkrWgpu3ImportResult.Failed(KrkrWgpu3KernelError.IMPORT_FAILED)
                }
                importActive = true
            }
            val app = context.applicationContext
            val importDir = File(app.cacheDir, "krkrwgpu3-kernel").apply { mkdirs() }
            var temp: File? = null
            try {
                val displayName = queryDisplayName(app, uri)
                temp = try {
                    File.createTempFile("krkrwgpu3_import_", ".part", importDir)
                } catch (error: Exception) {
                    Log.w(TAG, "Cannot create local kernel temp file", error)
                    return@withContext KrkrWgpu3ImportResult.Failed(KrkrWgpu3KernelError.IMPORT_FAILED)
                }
                val input = app.contentResolver.openInputStream(uri)
                    ?: throw IOException("Cannot open local kernel source: $uri")
                input.use { source ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = source.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
                KrkrWgpu3KernelStore.installLocal(app, displayName, temp)
                KrkrWgpu3ImportResult.Success
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Cannot import local krkrwgpu3 kernel", error)
                AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "KRKR_KERNEL_IMPORT", error = error)
                KrkrWgpu3ImportResult.Failed(KrkrWgpu3KernelError.IMPORT_FAILED)
            } finally {
                temp?.delete()
                synchronized(downloadLock) { importActive = false }
            }
        }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) {
                        cursor.getString(index)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "libkrkrwgpu3.so"
    }

    private fun fetchReleasesJson(): String? {
        val connection = openHttps(
            RELEASES_API,
            mapOf(
                "Accept" to "application/vnd.github+json",
                "Cache-Control" to "no-cache",
            ),
        )
        try {
            val code = connection.responseCode
            if (code !in 200..299) return null
            return connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                reader.readTextCapped(MAX_JSON_CHARS)
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun downloadTo(
        target: File,
        release: KrkrWgpu3KernelRelease,
        onProgress: (Long, Long) -> Unit,
    ) {
        val connection = openHttps(release.downloadUrl) { activeDownloadConnection = it }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes
            val byteLimit = if (release.sizeBytes > 0) release.sizeBytes else MAX_DOWNLOAD_BYTES
            var downloaded = 0L
            var lastReportAt = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > byteLimit || downloaded > MAX_DOWNLOAD_BYTES) {
                            throw IOException("krkrwgpu3 kernel exceeds expected size")
                        }
                        output.write(buffer, 0, read)
                        val now = System.currentTimeMillis()
                        if (now - lastReportAt >= 100 || (total > 0 && downloaded >= total)) {
                            lastReportAt = now
                            onProgress(downloaded, total)
                        }
                    }
                }
            }
            if (release.sizeBytes > 0 && downloaded != release.sizeBytes) {
                throw IOException("Unexpected krkrwgpu3 kernel size: $downloaded != ${release.sizeBytes}")
            }
            onProgress(downloaded, if (total > 0) total else downloaded)
        } finally {
            if (activeDownloadConnection === connection) activeDownloadConnection = null
            connection.disconnect()
        }
    }

    private fun openHttps(
        location: String,
        headers: Map<String, String> = emptyMap(),
        onConnection: ((HttpURLConnection?) -> Unit)? = null,
    ): HttpURLConnection {
        var current = location
        for (redirects in 0..5) {
            val uri = try {
                URI.create(current)
            } catch (error: IllegalArgumentException) {
                throw IOException("Invalid URL: $current", error)
            }
            if (!"https".equals(uri.scheme, ignoreCase = true)) {
                throw IOException("Refusing non-HTTPS URL: $current")
            }
            val connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", "TyranorNext/1.0")
                headers.forEach { (key, value) -> setRequestProperty(key, value) }
            }
            onConnection?.invoke(connection)
            val code = try {
                connection.responseCode
            } catch (error: IOException) {
                connection.disconnect()
                onConnection?.invoke(null)
                throw error
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val next = connection.getHeaderField("Location")
                connection.disconnect()
                onConnection?.invoke(null)
                if (next.isNullOrBlank()) throw IOException("Redirect from $current has no Location")
                current = uri.resolve(next.trim()).toString()
                continue
            }
            if (code !in 200..299) {
                connection.disconnect()
                onConnection?.invoke(null)
                throw IOException("HTTP $code from $current")
            }
            return connection
        }
        throw IOException("Too many redirects from $location")
    }

    internal fun parseKernelReleases(raw: String): List<KrkrWgpu3KernelRelease> {
        val releases = JSONArray(raw)
        val result = ArrayList<KrkrWgpu3KernelRelease>(MAX_RELEASES)
        for (index in 0 until releases.length()) {
            if (result.size >= MAX_RELEASES) break
            val release = releases.optJSONObject(index) ?: continue
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue
            val tag = release.optString("tag_name").trim()
            if (!TAG_PATTERN.matches(tag)) continue
            val assets = release.optJSONArray("assets") ?: continue
            val library = (0 until assets.length())
                .mapNotNull { assets.optJSONObject(it) }
                .firstOrNull { it.optString("name") == LIBRARY_ASSET } ?: continue
            val digestMatch = DIGEST_PATTERN.matchEntire(library.optString("digest").trim()) ?: continue
            val downloadUrl = library.optString("browser_download_url").trim()
            if (!downloadUrl.startsWith("https://")) continue
            result += KrkrWgpu3KernelRelease(
                tag = tag,
                sha256 = digestMatch.groupValues[1].lowercase(),
                downloadUrl = downloadUrl,
                sizeBytes = library.optLong("size", 0L),
            )
        }
        return result
    }
}
