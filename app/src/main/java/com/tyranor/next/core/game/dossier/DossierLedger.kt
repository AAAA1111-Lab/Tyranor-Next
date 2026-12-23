package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.guide.objects
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.DossierAssignment
import com.tyranor.next.core.game.storage.GameDataKeys
import com.tyranor.next.core.game.storage.GameDossierDao
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.GameKeys
import com.tyranor.next.core.game.storage.dossierDataKey
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * 需要实际搬动的数据。设置、书笺和攻略只改档案上的键，不搬。时长合并时从一份档案的键并入另一份；
 * 独立存档的位置由引擎按路径决定，只能搬文件。
 */
internal enum class DossierStore { PLAYTIME, SAVES, SAVE_VERSIONS }

/**
 * 一步数据搬动。目标已有数据时执行方拒绝覆盖（时长除外，按记录 id 合并），
 * 源没有数据时视为已完成，因此中断后可以从头续做。[engine] 仅存档目录解析使用。
 */
internal data class DossierMove(
    val store: DossierStore,
    val from: String,
    val to: String,
    val engine: String = "",
    val runtimePackage: String = "",
) {
    companion object {
        fun encode(moves: List<DossierMove>): String? {
            if (moves.isEmpty()) return null
            val array = JSONArray()
            for (move in moves) {
                array.put(
                    JSONObject().put("store", move.store.name).put("from", move.from).put("to", move.to)
                        .put("engine", move.engine).put("package", move.runtimePackage),
                )
            }
            return array.toString()
        }

        fun decode(text: String?): List<DossierMove> {
            if (text.isNullOrBlank()) return emptyList()
            return JSONArray(text).objects().mapNotNull { move ->
                // 其他版本写下的步骤种类不认识时跳过，不让整份档案卡住。
                val store = DossierStore.entries.firstOrNull { it.name == move.getString("store") } ?: return@mapNotNull null
                DossierMove(
                    store = store,
                    from = move.getString("from"),
                    to = move.getString("to"),
                    engine = move.optString("engine"),
                    runtimePackage = move.optString("package"),
                )
            }
        }

        /** 从最新日志 [journal] 里划掉刚完成的一步；执行期间追加的步骤保留。 */
        fun complete(journal: String?, done: DossierMove): String? = encode(decode(journal) - done)

        /** [pending] 里是否还有步骤要读写 [dossier] 的数据；步骤可能记在关联的另一份档案上。 */
        fun touches(dossier: GameDossierEntity, pending: List<GameDossierEntity>): Boolean {
            val keys = setOfNotNull(
                dossier.playtimeKey, dossier.boundUri, dossier.reattachUri, dossierDataKey(dossier.dossierId),
            )
            return pending.any { row ->
                val moves = decode(row.pendingMoves)
                moves.isNotEmpty() && (row.dossierId == dossier.dossierId || moves.any { it.from in keys || it.to in keys })
            }
        }

        /** 把仍在 [uri] 下的独立存档和本机历史版本收进档案 [dossierId]。 */
        fun parkSaves(uri: String, dossierId: String, game: ScanGame): List<DossierMove> =
            listOf(DossierStore.SAVES, DossierStore.SAVE_VERSIONS).map { of(it, uri, dossierDataKey(dossierId), game) }

        fun of(store: DossierStore, from: String, to: String, game: ScanGame) =
            DossierMove(store, from, to, game.engine.name, game.runtimeModulePackage.orEmpty())
    }
}

/**
 * 游戏库增删行时同步维护档案，与 `games` 的写入处于同一事务。
 *
 * 自动恢复只认「离线档案记着这个原路径，且引擎一致」：同一位置的条目重新出现（重新导入、
 * 存储卡重新挂载）。路径或文件夹名变了的游戏不自动匹配，由用户手动关联，避免把两款游戏混到一起。
 */
internal object DossierLedger {
    fun newId(): String = UUID.randomUUID().toString()

    /** 曾在此路径的离线档案能否直接接回 [game]。引擎未知的历史档案按路径接回。 */
    fun canReattach(dossier: GameDossierEntity, game: ScanGame): Boolean =
        dossier.boundUri == null && dossier.reattachUri == game.uri &&
            (dossier.engine == game.engine.name || dossier.engine == EngineType.UNKNOWN.name ||
                game.engine == EngineType.UNKNOWN)

    fun detach(dossier: GameDossierEntity, game: ScanGame, now: Long): GameDossierEntity =
        dossier.withSnapshot(game, now).copy(boundUri = null, reattachUri = game.uri, detachedAt = now)

    /** 新条目自己的键：沿用路径便于旧版本读取；路径已被某份档案用作键时改用私有键，不碰那份数据。 */
    fun assign(uri: String, taken: Set<String>, newId: () -> String = ::newId): DossierAssignment {
        val id = newId()
        return DossierAssignment(id, GameKeys.of(if (uri in taken) dossierDataKey(id) else uri))
    }

    fun takenKeys(existing: List<GameDossierEntity>): Set<String> = existing.flatMapTo(HashSet()) { it.keys.all }

    /**
     * 登记新进库的条目。返回需要按顺序写入的行：先让出原路径的旧档案，再是占用该路径的档案，
     * 否则会违反唯一约束。[assigned] 是条目发布到界面时已经定下的 id 和键。
     */
    fun register(
        games: List<ScanGame>,
        existing: List<GameDossierEntity>,
        now: Long,
        assigned: Map<String, DossierAssignment> = emptyMap(),
        newId: () -> String = ::newId,
    ): List<GameDossierEntity> {
        val bound = existing.mapNotNullTo(HashSet()) { it.boundUri }
        val byPath = existing.filter { it.reattachUri != null }.associateBy { it.reattachUri }
        val ids = existing.mapTo(HashSet()) { it.dossierId }
        val taken = takenKeys(existing)
        val released = ArrayList<GameDossierEntity>()
        val claimed = ArrayList<GameDossierEntity>()
        for (game in games.distinctBy(ScanGame::uri)) {
            if (game.uri in bound) continue
            val previous = byPath[game.uri]
            fun create(): GameDossierEntity {
                // 发布之后库里可能又有变化；定下的 id 或键已被占用时重新分配，不能盖掉别的档案。
                val own = assigned[game.uri]?.takeIf { it.dossierId !in ids && it.keys.all.none(taken::contains) }
                    ?: assign(game.uri, taken, newId)
                return GameDossierEntity.create(own.dossierId, game, now, keys = own.keys)
            }
            when {
                previous == null -> claimed += create()
                canReattach(previous, game) -> claimed += previous.withSnapshot(game, now).copy(
                    boundUri = game.uri,
                    reattachUri = null,
                    detachedAt = null,
                    pendingMoves = DossierMove.encode(
                        DossierMove.decode(previous.pendingMoves) +
                            DossierMove.of(DossierStore.SAVES, dossierDataKey(previous.dossierId), game.uri, game),
                    ),
                )
                else -> {
                    // 数据留在旧档案自己的键下，新条目另用一套键；只有存档目录要腾出来。
                    released += previous.copy(
                        reattachUri = null,
                        pendingMoves = DossierMove.encode(
                            DossierMove.decode(previous.pendingMoves) +
                                DossierMove.parkSaves(game.uri, previous.dossierId, previous.toModel()),
                        ),
                        updatedAt = now,
                    )
                    claimed += create()
                }
            }
        }
        return released + claimed
    }

    /** 把离线快照里的资料补回重新进库的条目。扫描得到的引擎、启动目标和模块绑定以当前结果为准。 */
    fun restoreProfile(
        game: ScanGame,
        dossier: GameDossierEntity,
        replace: Boolean = false,
        coverUsable: (String) -> Boolean,
    ): ScanGame {
        val saved = dossier.toModel()
        val cover = saved.coverUri?.takeIf(coverUsable)
        val placeholder = saved.engine == EngineType.UNKNOWN && (saved.titles == GameTitles.Empty ||
            (saved.launchTarget.isBlank() && saved.runtimeModulePackage.isNullOrBlank() &&
                saved.titles == GameTitles(legacy = saved.title)))
        // 手动解决资料冲突时只采用胜出的一组，不能从落选作品补齐缺失绑定或封面。
        val fallback = game.takeUnless { replace }
        return game.copy(
            // 补建的历史档案只有文件夹名，扫描得到的标题更准确。
            title = saved.title.takeIf { it.isNotBlank() && saved.engine != EngineType.UNKNOWN } ?: game.title,
            titles = if (placeholder) game.titles else saved.titles,
            coverUri = cover ?: fallback?.coverUri,
            coverSource = if (cover != null) saved.coverSource else fallback?.coverSource,
            vndbId = saved.vndbId ?: fallback?.vndbId,
            bangumiId = saved.bangumiId ?: fallback?.bangumiId,
            hikarinagiId = saved.hikarinagiId ?: fallback?.hikarinagiId,
            nextmoeId = saved.nextmoeId ?: fallback?.nextmoeId,
            metadataTitle = saved.metadataTitle ?: fallback?.metadataTitle,
            launchFile = saved.launchFile ?: game.launchFile,
            openTime = maxOf(saved.openTime, game.openTime),
        )
    }

    /** `games` 行即将删除：在同一事务里转为离线并保存快照。缺档案的行先补建，保证数据仍可找回。 */
    suspend fun onRemoved(dao: GameDossierDao, games: List<ScanGame>, now: Long) {
        if (games.isEmpty()) return
        val bound = dao.all().filter { it.boundUri != null }.associateBy { it.boundUri }
        dao.upsert(
            games.map { game ->
                val own = GameDataKeys.assignments()[game.uri]
                val row = bound[game.uri] ?: if (own == null) GameDossierEntity.create(newId(), game, now)
                else GameDossierEntity.create(own.dossierId, game, now, keys = own.keys)
                detach(row, game, now)
            },
        )
    }

    suspend fun onAdded(dao: GameDossierDao, games: List<ScanGame>, now: Long) {
        if (games.isEmpty()) return
        // 单行顺序写入，先让出路径再占用。
        for (row in register(games, dao.all(), now, GameDataKeys.assignments())) dao.upsert(listOf(row))
    }
}

/**
 * 旧版本升级前就已移出库的游戏：时长、设置和书笺仍按旧路径留在应用里。
 * 为这些没有档案的键补建离线档案，标题取文件夹名，引擎未知。待办还要搬走的键已有归属，不算无主。
 * 路径现在另有游戏时（例如回滚到旧版本期间写下的数据）只建离线档案，不登记自动接回。
 */
internal fun orphanDossiers(
    keys: Collection<String>,
    existing: List<GameDossierEntity>,
    now: Long,
    titleOf: (String) -> String,
    newId: () -> String = DossierLedger::newId,
): List<GameDossierEntity> {
    val known = existing.flatMapTo(HashSet()) { row ->
        row.keys.all + DossierMove.decode(row.pendingMoves).filter { it.store == DossierStore.PLAYTIME }.map { it.from }
    }
    val occupied = existing.flatMapTo(HashSet()) { listOfNotNull(it.boundUri, it.reattachUri) }
    return keys.distinct().filter { it.isNotBlank() && it !in known && !it.startsWith("dossier:") }.map { uri ->
        GameDossierEntity.create(
            id = newId(),
            game = ScanGame(titleOf(uri), uri, EngineType.UNKNOWN, launchTarget = ""),
            now = now,
            boundUri = null,
            reattachUri = uri.takeIf { it !in occupied },
            detachedAt = now,
        )
    }
}
