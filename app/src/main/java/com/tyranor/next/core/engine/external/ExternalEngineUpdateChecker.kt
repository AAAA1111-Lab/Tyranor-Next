package com.tyranor.next.core.engine.external

import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import android.os.SystemClock
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.core.net.httpJsonResult
import com.tyranor.next.core.net.optNonBlankString
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** GitHub 项目及正式发布的标签前缀，标签去掉前缀后须与 APK 的数字版本名一致。 */
data class ExternalEngineReleaseSource(val repository: String, val tagPrefix: String = "") {
    val releasesUrl: String get() = "https://github.com/$repository/releases"
}

data class ExternalEngineUpdate(
    val installedVersion: String,
    val latestVersion: String,
)

object ExternalEngineUpdateChecker {
    private const val RELEASE_CACHE_MS = 30 * 60_000L
    private const val RETRY_DELAY_MS = 60_000L
    private val numericVersion = Regex("[0-9]+(?:\\.[0-9]+)*")
    private val requests = Semaphore(3)
    private val cache = ConcurrentHashMap<ExternalEngineReleaseSource, CachedRelease>()

    /** 每个发布源独立合并请求。只缓存远端版本，每次都用最新的本机快照比较。 */
    internal class CachedRelease(
        private val source: ExternalEngineReleaseSource,
        private val now: () -> Long = SystemClock::elapsedRealtime,
    ) {
        private val lock = Mutex()
        private var version: String? = null
        private var refreshAfter = 0L

        suspend fun check(installed: String, request: suspend () -> HttpJsonResult): ExternalEngineUpdate? =
            lock.withLock {
                if (now() >= refreshAfter) {
                    val response = request()
                    val release = response.json.takeIf { response.status in 200..299 }
                    if (release != null) {
                        version = versionFromRelease(source, release)
                    } else if (response.status != 404) {
                        AppDiagnostics.record(
                            AppDiagnosticOperation.UPDATE, "EXTERNAL_RELEASE",
                            status = response.status, warning = version != null,
                        )
                    }
                    refreshAfter = now() + if (release == null) RETRY_DELAY_MS else RELEASE_CACHE_MS
                }
                val latest = version ?: return@withLock null
                if (isNewerVersion(latest, installed)) ExternalEngineUpdate(installed, latest) else null
            }
    }

    internal suspend fun check(source: ExternalEngineReleaseSource, installed: String): ExternalEngineUpdate? =
        cache.computeIfAbsent(source) { CachedRelease(it) }.check(installed) {
            requests.withPermit {
                httpJsonResult(
                    "https://api.github.com/repos/${source.repository}/releases/latest",
                    headers = mapOf("Accept" to "application/vnd.github+json"),
                )
            }
        }

    internal fun versionFromRelease(source: ExternalEngineReleaseSource, release: JSONObject): String? {
        if (release.optBoolean("draft") || release.optBoolean("prerelease")) return null
        val tag = release.optNonBlankString("tag_name") ?: return null
        if (!tag.startsWith(source.tagPrefix)) return null
        val version = tag.removePrefix(source.tagPrefix)
        if (!numericVersion.matches(version)) return null
        val assets = release.optJSONArray("assets") ?: return null
        return version.takeIf {
            (0 until assets.length()).any { index ->
                assets.optJSONObject(index)?.optNonBlankString("name")?.endsWith(".apk", ignoreCase = true) == true
            }
        }
    }

    internal fun isNewerVersion(candidate: String, installed: String): Boolean {
        val latest = versionParts(candidate) ?: return false
        val current = versionParts(installed) ?: return false
        for (index in 0 until maxOf(latest.size, current.size)) {
            val difference = (latest.getOrNull(index) ?: 0).compareTo(current.getOrNull(index) ?: 0)
            if (difference != 0) return difference > 0
        }
        return false
    }

    private fun versionParts(version: String): List<Int>? {
        if (!numericVersion.matches(version)) return null
        return version.split('.').map { it.toIntOrNull() ?: return null }
    }
}
