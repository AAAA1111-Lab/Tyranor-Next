package com.tyranor.next.core.cover

import android.content.Context
import android.net.Uri
import android.util.Log
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.net.MAX_JSON_CHARS
import com.tyranor.next.core.net.optNonBlankString
import com.tyranor.next.core.net.readTextCapped
import com.tyranor.next.core.net.vndbThrottle
import com.tyranor.next.core.settings.AppSettingsStore
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID

data class VndbCandidate(
    val id: String,
    val title: String,
    val originalTitle: String,
    val developer: String,
    val released: String,
    /** 按「VNDB 封面大图」开关解析后的下载地址：开=原图 image.url，关=缩略图 image.thumbnail。 */
    val coverUrl: String,
    /** 始终为缩略图（image.thumbnail），供搜索预览省流量使用。 */
    val thumbnailUrl: String,
    val names: TitleNames = emptyMap(),
)

object VndbCoverService {
    private const val TAG = "VndbCoverService"
    private const val ENDPOINT = "https://api.vndb.org/kana/vn"
    private const val FIELDS =
        "title,alttitle,titles.lang,titles.title,titles.latin,titles.official,titles.main,released,image.url,image.thumbnail,developers.name,developers.original"

    internal fun parseSearchResults(text: String, preferLarge: Boolean): List<VndbCandidate> {
        val results = JSONObject(text).optJSONArray("results") ?: return emptyList()
        return buildList {
            for (i in 0 until results.length()) {
                val obj = results.optJSONObject(i) ?: continue
                val candidate = parseCandidate(obj, preferLarge)
                if (candidate.id.isNotBlank()) add(candidate)
            }
        }
    }

    internal fun customCoverExtension(mimeType: String?): String =
        when (mimeType?.trim()?.lowercase()?.substringAfterLast('/')) {
            "png" -> "png"
            "webp" -> "webp"
            "gif" -> "gif"
            else -> "jpg"
        }

    /** 相册图片校验后原子移入本次保存独占的路径；旧请求清理时不能删除另一次提交的图片。 */
    fun saveCustomCover(
        context: Context,
        game: ScanGame,
        pickedUri: Uri,
        expectedGeneration: Long? = null,
    ): ScanGame? {
        val ext = customCoverExtension(context.contentResolver.getType(pickedUri))
        return saveCustomCoverFromStream(
            context = context,
            game = game,
            ext = ext,
            openStream = { context.contentResolver.openInputStream(pickedUri) },
            expectedGeneration = expectedGeneration,
        )
    }

    internal fun saveCustomCoverFromStream(
        context: Context,
        game: ScanGame,
        ext: String,
        openStream: () -> InputStream?,
        toUriString: (File) -> String = { Uri.fromFile(it).toString() },
        expectedGeneration: Long? = null,
    ): ScanGame? {
        val dir = persistentCoverDir(context)
        if (!dir.exists() && !dir.mkdirs()) return null
        val gameKey = stableKey(game.uri)
        val generation = expectedGeneration ?: GameLibraryFacade.bindingRevision(game.uri).entryGeneration
        val wasInLibrary = expectedGeneration != null || GameLibraryFacade.loadGames(context).any { it.uri == game.uri }
        var tmpFile: File? = null
        var createdTarget: String? = null
        return try {
            val tempFile = File.createTempFile("custom_${gameKey}_", ".$ext.tmp", dir)
            tmpFile = tempFile
            var total = 0L
            openStream()?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > CoverImageCache.MAX_COVER_BYTES) return null
                        output.write(buffer, 0, read)
                    }
                }
            } ?: return null
            if (total <= 0L) return null
            val target = File(dir, "custom_${gameKey}_${UUID.randomUUID()}.$ext")
            val targetUri = toUriString(target)
            CoverImageCache.moveTempCover(tempFile, target)
            createdTarget = targetUri
            if (!wasInLibrary) {
                // 未入库条目的独立调用只生成副本，不能修改复制期间刚入库的同路径游戏。
                CoverImageCache.deleteCachedCover(context, game.coverUri, exceptUri = targetUri)
                createdTarget = null
                return game.copy(coverUri = targetUri, coverSource = AppSettingsStore.COVER_SOURCE_CUSTOM)
            }
            var replacedCoverUri: String? = null
            val commit = GameLibraryFacade.commitCoverUpdate(context, game.uri, generation, confirmUnchanged = true) { current ->
                replacedCoverUri = current.coverUri
                current.copy(coverUri = targetUri, coverSource = AppSettingsStore.COVER_SOURCE_CUSTOM)
            }
            if (commit.committedCoverUri == targetUri) createdTarget = null
            val persisted = commit.game ?: return null
            GameLibraryFacade.notifyGamesChanged()
            CoverImageCache.deleteCachedCover(context, replacedCoverUri, exceptUri = targetUri)
            persisted
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            tmpFile?.delete()
            createdTarget?.let { discardUncommittedCover(context, it, game.coverUri) }
        }
    }

    fun searchCandidates(context: Context, keyword: String, limit: Int, boundId: String? = null): List<VndbCandidate> {
        val query = cleanTitle(keyword)
        if (query.isBlank() && boundId.isNullOrBlank()) return emptyList()

        val body = JSONObject()
            .put("filters", if (boundId.isNullOrBlank()) JSONArray().put("search").put("=").put(query)
                else JSONArray().put("id").put("=").put(boundId))
            .put("fields", FIELDS)
            .put("results", limit.coerceIn(1, 10))
        if (boundId.isNullOrBlank()) body.put("sort", "searchrank")

        vndbThrottle.await()

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "TyranorNext/1.0")
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }
            if (conn.responseCode !in 200..299) throw CoverSearchException(CoverErrorCode.VNDB_NETWORK)
            // 与 httpJson 的 readTextCapped 同上限（BK-22）：超大响应触顶抛 IllegalStateException
            // → 下方既有泛 catch → CoverSearchException(VNDB_NETWORK)，无新失败形态
            val text = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readTextCapped(MAX_JSON_CHARS) }
            parseSearchResults(text, AppSettingsStore.isVndbLargeCover(context))
        } catch (e: CoverSearchException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 与 HttpJson 同口径：脱敏 Log.w 留排障线索，再收敛为类型化错误码
            Log.w(TAG, "vndb search request failed", e)
            throw CoverSearchException(CoverErrorCode.VNDB_NETWORK)
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseCandidate(o: JSONObject, preferLarge: Boolean): VndbCandidate {
        var chineseTitle = ""
        var originalTitle = o.optNonBlankString("alttitle").orEmpty()
        o.optJSONArray("titles")?.let { titles ->
            for (i in 0 until titles.length()) {
                val t = titles.optJSONObject(i) ?: continue
                val lang = t.optNonBlankString("lang").orEmpty()
                val title = t.optNonBlankString("title").orEmpty()
                if ((lang == "zh-Hans" || lang == "zh-Hant" || lang == "zh") && chineseTitle.isEmpty()) {
                    chineseTitle = title
                }
                if (t.optBoolean("main", false) && originalTitle.isEmpty()) originalTitle = title
            }
        }
        val image = o.optJSONObject("image")
        // image.url 为原图（实测 v17 1080×1529），image.thumbnail 仅 256×362；
        // 大图开关关闭时沿用缩略图，避免额外流量。
        val largeUrl = image?.optNonBlankString("url").orEmpty()
        val thumbnailUrl = firstNonEmpty(image?.optNonBlankString("thumbnail"), largeUrl)
        val devs = o.optJSONArray("developers")
        val developers = buildList {
            if (devs != null) {
                for (i in 0 until devs.length()) {
                    if (size >= 3) break
                    val d = devs.optJSONObject(i) ?: continue
                    val name = firstNonEmpty(d.optNonBlankString("original"), d.optNonBlankString("name"))
                    if (name.isNotBlank()) add(name)
                }
            }
        }.joinToString(" / ")
        val fallbackTitle = o.optNonBlankString("title")
        return VndbCandidate(
            id = o.optNonBlankString("id").orEmpty(),
            title = firstNonEmpty(chineseTitle, fallbackTitle),
            originalTitle = firstNonEmpty(originalTitle, fallbackTitle),
            developer = developers,
            released = o.optNonBlankString("released").orEmpty(),
            coverUrl = if (preferLarge) firstNonEmpty(largeUrl, thumbnailUrl) else thumbnailUrl,
            thumbnailUrl = thumbnailUrl,
            names = LocalizedTitleResolver.vndb(o.optJSONArray("titles")),
        )
    }

}
