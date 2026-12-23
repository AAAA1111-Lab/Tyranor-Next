package com.tyranor.next.core.game.dossier

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.tyranor.next.core.game.guide.LocalGuide
import com.tyranor.next.core.game.guide.LocalGuideStore
import com.tyranor.next.core.game.guide.WorkGuide
import com.tyranor.next.core.game.guide.WorkGuideService
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.notes.GameNotes
import com.tyranor.next.core.game.playtime.GamePlaytimeRepository
import com.tyranor.next.core.game.playtime.PlaytimeRecordSnapshot
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.storage.GameDossierEntity
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** 导出包的内容；与 Android 无关，便于单独核对格式。 */
internal class DossierExport(
    val dossierId: String,
    val createdAt: Long,
    val detachedAt: Long?,
    val linked: Boolean,
    val game: ScanGame,
    val playtime: List<PlaytimeRecordSnapshot>,
    val settings: JSONObject?,
    val notes: GameNotes?,
    val guide: LocalGuide?,
    val guideText: String?,
    val work: WorkGuide?,
    val cover: File?,
    /** 每份存档的根目录与其中的文件。 */
    val saves: List<Pair<File, List<File>>>,
    val saveVersions: List<File>,
) {
    fun writeTo(output: OutputStream, checkActive: () -> Unit = {}) {
        ZipOutputStream(output).use { zip ->
            zip.json("dossier.json", manifest())
            zip.json("playtime.json", playtimeJson())
            settings?.let { zip.json("settings.json", it) }
            notes?.let { zip.json("notes.json", notesJson(it)) }
            guideText?.let { zip.text("guide.txt", it) }
            work?.let { zip.json("about.json", aboutJson(it)) }
            cover?.let { zip.file("cover.${it.extension.ifBlank { "jpg" }}", it) }
            saves.forEachIndexed { index, (root, files) ->
                val folder = "saves/${index + 1}-${game.engine.name}"
                for (file in files) {
                    checkActive()
                    zip.file("$folder/${file.relativeTo(root).invariantSeparatorsPath}", file)
                }
            }
            for (version in saveVersions) {
                checkActive()
                zip.file("save_versions/${version.name}", version)
            }
        }
    }

    private fun manifest() = JSONObject()
        .put("format", FORMAT_VERSION)
        .put("id", dossierId)
        .put("title", game.title)
        .put("titles", JSONObject(game.titles.encode()))
        .put("engine", game.engine.name)
        .put("linked", linked)
        .put("last_path", game.uri)
        .put("launch_target", game.launchTarget)
        .put("launch_file", game.launchFile)
        .put("created_at", instant(createdAt))
        .put("detached_at", detachedAt?.let(::instant))
        .put("last_opened_at", game.openTime.takeIf { it > 0L }?.let(::instant))
        .put("metadata_title", game.metadataTitle)
        .put(
            "bindings",
            JSONObject().put("vndb", game.vndbId).put("bangumi", game.bangumiId)
                .put("hikarinagi", game.hikarinagiId).put("nextmoe", game.nextmoeId),
        )
        .put("playtime_ms", playtime.sumOf(PlaytimeRecordSnapshot::durationMillis))

    private fun playtimeJson() = JSONObject().put(
        "records",
        JSONArray().apply {
            for (record in playtime.sortedBy(PlaytimeRecordSnapshot::sessionOrderMillis)) {
                put(
                    JSONObject().put("id", record.recordId).put("session", record.sessionId)
                        .put("duration_ms", record.durationMillis)
                        .put("started_at", instant(record.wallStartedAtMillis ?: record.sessionOrderMillis))
                        .put("ended_at", record.endedAtMillis?.let(::instant))
                        .put(
                            "days",
                            JSONObject().apply {
                                for (day in record.days) {
                                    put(java.time.LocalDate.ofEpochDay(day.epochDay).toString(), day.millis)
                                }
                            },
                        ),
                )
            }
        },
    )

    private fun notesJson(notes: GameNotes) = JSONObject().put("text", notes.text)
        .put("updated_at", notes.updatedAt.takeIf { it > 0L }?.let(::instant))
        .put(
            "reached_endings",
            JSONObject().apply { notes.reachedEndings.forEach { (id, keys) -> put(id, JSONArray(keys.sorted())) } },
        )

    private fun aboutJson(work: WorkGuide) = JSONObject()
        .put("work_id", work.workId)
        .put("release_date", work.releaseDate)
        .put(
            "intros",
            JSONArray().apply {
                work.intros.forEach { put(JSONObject().put("lang", it.lang).put("machine", it.machine).put("text", it.value)) }
            },
        )
        .put("tags", JSONArray(work.tags.map { it.name }))
        .put("companies", JSONArray(work.companies.map { it.name }))

    private fun ZipOutputStream.json(name: String, value: JSONObject) = text(name, value.toString(2))

    private fun ZipOutputStream.text(name: String, value: String) {
        putNextEntry(ZipEntry(name))
        write(value.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun ZipOutputStream.file(name: String, file: File) {
        putNextEntry(ZipEntry(name).apply { time = file.lastModified() })
        Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { it.copyTo(this) }
        closeEntry()
    }

    companion object {
        const val FORMAT_VERSION = 1

        private fun instant(millis: Long): String = Instant.ofEpochMilli(millis).toString()
    }
}

/** 收集一份档案的全部应用管理数据并写到用户选择的位置。只读取数据；失败时清掉写了一半的目标文件。 */
internal class GameDossierExporter(context: Context) {
    private val app = context.applicationContext

    suspend fun export(row: GameDossierEntity, game: ScanGame, destination: Uri) {
        // 外部存储暂时不可用时找不到那里的存档，不能导出一份缺存档却报告成功的档案。
        if (GameSaveManager.keepsSavesInExternalFiles(game.engine) && app.getExternalFilesDir(null) == null) {
            throw IOException("External app storage is unavailable")
        }
        val data = DossierData(app)
        GamePlaytimeRepository.refresh(app)
        val guide = LocalGuideStore.current(app, row.guideKey)
        val content = DossierExport(
            dossierId = row.dossierId,
            createdAt = row.createdAt,
            detachedAt = row.detachedAt,
            linked = row.boundUri != null,
            game = game,
            playtime = GamePlaytimeRepository.snapshots(app, row.playtimeKey),
            settings = data.settings(row.settingsKey),
            notes = data.notes(row.notesKey),
            guide = guide,
            guideText = guide?.let { LocalGuideStore.text(app, row.guideKey, it) },
            work = game.nextmoeId?.let { WorkGuideService.cachedWork(app, it) },
            cover = managedCoverFile(app, game.coverUri),
            saves = data.saveFiles(row),
            saveVersions = data.versionFiles(row),
        )
        val coroutine = currentCoroutineContext()
        val staging = File.createTempFile("game_dossier_", ".zip", app.cacheDir)
        var delivered = false
        try {
            staging.outputStream().use { content.writeTo(it, coroutine::ensureActive) }
            val output = app.contentResolver.openOutputStream(destination, "wt")
                ?: throw IOException("Export destination is unavailable")
            output.use { target ->
                staging.inputStream().use { source ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        coroutine.ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        target.write(buffer, 0, count)
                    }
                }
            }
            delivered = true
        } finally {
            staging.delete()
            if (!delivered) discard(destination)
        }
    }

    private fun discard(destination: Uri) {
        try {
            DocumentsContract.deleteDocument(app.contentResolver, destination)
        } catch (_: Exception) {
            // 提供方不支持删除时只能留下文件；导出失败已由调用方提示。
        }
    }
}
