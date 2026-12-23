package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.game.guide.objects
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.GameRecordCodec
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.GameKeys
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 档案表在 prefs 中的镜像。只在档案表为空时读回，用于恢复备份和版本回滚后保住原有 id。 */
internal object DossierBackupCodec {
    fun encode(rows: List<GameDossierEntity>): String {
        val array = JSONArray()
        for (row in rows) {
            array.put(
                JSONObject()
                    .put("id", row.dossierId)
                    .put("bound", row.boundUri)
                    .put("reattach", row.reattachUri)
                    .put("playtime", row.playtimeKey)
                    .put("settings", row.settingsKey)
                    .put("notes", row.notesKey)
                    .put("guide", row.guideKey)
                    .put("game", GameRecordCodec.serializeGame(row.toModel()))
                    .put("created", row.createdAt)
                    .put("detached", row.detachedAt)
                    .put("replacedBy", row.replacedBy)
                    .put("moves", row.pendingMoves)
                    .put("updated", row.updatedAt),
            )
        }
        return array.toString()
    }

    /** v8 会重写共享档案镜像并丢掉名称扩展。离线条目没有 games 行，另按永久 id 保留名称。 */
    fun encodeTitles(rows: List<GameDossierEntity>): String = JSONObject().apply {
        for (row in rows) {
            if (row.boundUri == null && row.titleSnapshot != null) {
                put(row.dossierId, GameRecordCodec.serializeGame(row.toModel()))
            }
        }
    }.toString()

    fun decodeTitles(text: String?): Map<String, ScanGame> {
        if (text.isNullOrBlank()) return emptyMap()
        val json = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return emptyMap()
        }
        return buildMap {
            for (id in json.keys()) {
                val line = json.opt(id) as? String ?: continue
                GameRecordCodec.parseGame(line)?.let { put(id, it) }
            }
        }
    }

    fun decode(text: String?, titles: Map<String, ScanGame> = emptyMap()): List<GameDossierEntity> {
        if (text.isNullOrBlank()) return emptyList()
        val rows = try {
            JSONArray(text).objects()
        } catch (_: JSONException) {
            return emptyList()
        }
        // 单条损坏只丢弃该条；重复的 id、时长键或路径保留先出现的一条，避免违反唯一约束。
        val ids = HashSet<String>()
        val keys = HashSet<String>()
        val paths = HashSet<String>()
        val legacy = mutableListOf<DossierV7Row>()
        val decoded = rows.mapNotNull { row ->
            val id = row.optString("id")
            // 早期测试版的镜像只有一个 key，四项数据共用。
            val key = row.text("playtime") ?: row.optString("key")
            val line = row.optString("game")
            val backup = titles[id]
            val game = if (backup == null) GameRecordCodec.parseGame(line) else {
                GameRecordCodec.parse(line, mapOf(backup.uri to backup)).singleOrNull()
            }
            if (id.isBlank() || key.isBlank() || game == null || !ids.add(id) || !keys.add(key)) return@mapNotNull null
            if (row.isNull("playtime")) legacy += DossierV7Row(id, key, row.text("moves"))
            GameDossierEntity.create(
                id = id,
                game = game,
                now = row.optLong("created"),
                boundUri = row.text("bound"),
                keys = GameKeys(
                    key, row.text("settings") ?: key, row.text("notes") ?: key, row.text("guide") ?: key,
                ),
                reattachUri = (row.text("reattach") ?: key.takeIf { row.isNull("playtime") && row.isNull("bound") && !it.startsWith("dossier:") })
                    ?.takeIf(paths::add),
                detachedAt = if (row.isNull("detached")) null else row.optLong("detached"),
            ).copy(
                replacedBy = row.text("replacedBy"),
                pendingMoves = row.text("moves"),
                updatedAt = row.optLong("updated"),
            )
        }.distinctBy { it.boundUri ?: it.dossierId }
        if (legacy.none { it.pendingMoves != null }) return decoded
        val upgraded = upgradeV7Dossiers(legacy)
        return decoded.map { row ->
            val old = upgraded[row.dossierId] ?: return@map row
            row.withKeys(old.keys).copy(pendingMoves = old.pendingMoves)
        }
    }

    /**
     * 镜像与当前库对齐：条目还在库里才保持关联，不在库里转为离线。
     * 离线档案原路径上又有同引擎条目时，由随后的登记流程接回。
     */
    fun reconcile(row: GameDossierEntity, games: List<ScanGame>): GameDossierEntity {
        val bound = row.boundUri ?: return row
        val detached = row.copy(boundUri = null, reattachUri = bound, detachedAt = row.updatedAt)
        val current = games.firstOrNull { it.uri == bound } ?: return detached
        return if (DossierLedger.canReattach(detached, current)) row else detached
    }

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
}
