package com.tyranor.next.core.game.storage

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Relation
import com.tyranor.next.core.game.model.GameLocalizedTitle
import com.tyranor.next.core.game.model.GameTitleLanguage
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.resolveTitleVariants

@Entity(
    tableName = "game_localized_titles",
    primaryKeys = ["game_uri", "language"],
    foreignKeys = [ForeignKey(
        entity = GameEntity::class, parentColumns = ["uri"], childColumns = ["game_uri"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class GameLocalizedTitleEntity(
    @ColumnInfo(name = "game_uri") val gameUri: String,
    val language: String,
    @ColumnInfo(name = "scraped_title") val scraped: String?,
    @ColumnInfo(name = "manual_title") val manual: String?,
    val source: String?,
    val migrated: Boolean,
)

internal fun GameTitles.rows(uri: String) = localized.map { (lang, name) ->
    GameLocalizedTitleEntity(uri, lang.code, name.storedScraped, name.manual, name.source, name.migrated)
}

/** Room batches child lookups for a whole library, recent list or shortcut selection. */
internal data class GameWithTitles(
    @Embedded val game: GameEntity,
    @Relation(parentColumn = "uri", entityColumn = "game_uri") val names: List<GameLocalizedTitleEntity>,
) {
    fun toModel(): ScanGame {
        val base = game.toModel()
        if (names.isEmpty()) return base
        val localized = buildMap {
            for (row in names) {
                val lang = GameTitleLanguage.parse(row.language) ?: continue
                put(lang, GameLocalizedTitle(row.scraped, row.manual, row.source, row.migrated))
            }
        }
        return base.copy(titles = base.titles.copy(localized = localized.resolveTitleVariants()))
    }
}
