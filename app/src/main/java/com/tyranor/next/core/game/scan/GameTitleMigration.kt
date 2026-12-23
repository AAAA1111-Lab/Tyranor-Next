package com.tyranor.next.core.game.scan

import android.content.Context
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameLibraryFacade
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Offline upgrade for directory-based games. Never rescan the whole library or remove an entry. */
internal object GameTitleMigration {
    // A file stem, engine title, runtime-module label or player-provided title cannot be reconstructed
    // from the directory alone. Leave those to the regular scanner / title feedback path.
    private val useScanner = setOf(
        EngineType.IMPACTO, EngineType.AGE, EngineType.XSYS4, EngineType.XSYS35, EngineType.SIGLUS,
        EngineType.RUNTIME_MODULE, EngineType.PSP, EngineType.NINTENDO_SWITCH, EngineType.RUFFLE,
        EngineType.UNKNOWN, EngineType.SYSTEMNNN,
    )

    internal fun restoreOriginal(game: ScanGame, directoryName: String): ScanGame {
        if (game.titles.legacy != game.title || game.engine.isManual || game.engine in useScanner ||
            game.runtimeModulePackage != null || directoryName.isBlank()
        ) return game
        return game.copy(title = directoryName, titles = game.titles.afterScan(directoryName))
    }

    /** Runs on the library command's IO dispatcher. No file access inside the library lock. */
    suspend fun reconcile(context: Context) {
        val originals = mutableMapOf<String, String>()
        for (game in GameLibraryFacade.loadGames(context)) {
            currentCoroutineContext().ensureActive()
            if (game.titles.legacy != game.title || game.engine.isManual || game.engine in useScanner) continue
            val path = GamePathUtils.safUriToPath(game.uri) ?: continue
            val dir = File(path)
            if (dir.isAbsolute && dir.isDirectory) originals[game.uri] = dir.name
        }
        if (originals.isEmpty()) return
        GameLibraryFacade.updateGames(context) { games ->
            games.map { game -> originals[game.uri]?.let { restoreOriginal(game, it) } ?: game }
        }
    }
}
