package com.tyranor.next.ui.dossier

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.dossier.DossierError
import com.tyranor.next.core.game.dossier.DossierField
import com.tyranor.next.core.game.dossier.DossierMatch
import com.tyranor.next.core.game.dossier.DossierResult
import com.tyranor.next.core.game.dossier.GameDossier
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.ui.common.formatCompactPlaytime
import com.tyranor.next.ui.common.notice.AppNotice

@get:StringRes
internal val DossierError.message: Int
    get() = when (this) {
        DossierError.NOT_FOUND -> R.string.dossier_error_not_found
        DossierError.IN_USE -> R.string.dossier_error_in_use
        DossierError.GAME_RUNNING -> R.string.dossier_error_running
        DossierError.CHANGED -> R.string.dossier_error_changed
        DossierError.UNRESOLVED_CONFLICT -> R.string.dossier_error_conflict
        DossierError.STORAGE -> R.string.dossier_error_storage
        DossierError.INCOMPLETE -> R.string.dossier_error_storage
        DossierError.PARTIAL -> R.string.dossier_error_partial
    }

@get:StringRes
internal val DossierField.label: Int
    get() = when (this) {
        DossierField.PROFILE -> R.string.dossier_field_profile
        DossierField.SETTINGS -> R.string.dossier_field_settings
        DossierField.NOTES -> R.string.dossier_field_notes
        DossierField.GUIDE -> R.string.dossier_field_guide
        DossierField.SAVES -> R.string.dossier_field_saves
    }

/** 提示操作结果并返回是否成功。 */
internal fun DossierResult<Unit>.announce(
    context: Context,
    @StringRes success: Int,
    @StringRes storageFailure: Int = R.string.dossier_error_storage,
): Boolean {
    val message = when (this) {
        is DossierResult.Success -> success
        is DossierResult.Failure -> if (error == DossierError.STORAGE) storageFailure else error.message
    }
    val succeeded = this is DossierResult.Success
    AppNotice.makeText(
        context, AppLocaleController.wrap(context).getString(message), Toast.LENGTH_SHORT,
        if (succeeded) AppNotice.Kind.Success else AppNotice.Kind.Failure,
    ).show()
    return succeeded
}

@Composable
internal fun dossierEngineName(engine: EngineType): String = when (engine) {
    EngineType.UNKNOWN -> stringResource(R.string.engine_name_unknown)
    EngineType.RUNTIME_MODULE -> stringResource(R.string.engine_name_runtime_module)
    else -> engine.displayName
}

@Composable
internal fun dossierPlaytime(millis: Long): String =
    formatCompactPlaytime(millis) { minutes -> stringResource(R.string.game_shelf_minutes, minutes) }

/** 列表摘要：引擎、状态与累计时长；[match] 是与当前游戏的相似线索。 */
@Composable
internal fun dossierSummary(dossier: GameDossier, missing: Boolean, match: DossierMatch = DossierMatch.NONE): String {
    val hint = when (match) {
        DossierMatch.SAME_WORK -> stringResource(R.string.dossier_match_work)
        DossierMatch.SAME_NAME -> stringResource(R.string.dossier_match_name)
        DossierMatch.NONE -> null
    }
    val status = when {
        dossier.incomplete -> R.string.dossier_status_incomplete
        dossier.linked && missing -> R.string.dossier_status_missing
        dossier.linked -> R.string.dossier_status_linked
        dossier.replaced -> R.string.dossier_status_replaced
        else -> R.string.dossier_status_detached
    }
    val playtime = if (dossier.playtimeMillis > 0L) {
        stringResource(R.string.dossier_playtime, dossierPlaytime(dossier.playtimeMillis))
    } else {
        stringResource(R.string.dossier_playtime_none)
    }
    return listOfNotNull(hint, dossierEngineName(dossier.game.engine), stringResource(status), playtime).joinToString(" · ")
}

internal fun matchesDossierQuery(query: String, vararg names: String?): Boolean {
    val needle = query.trim()
    return needle.isEmpty() || names.any { it?.contains(needle, ignoreCase = true) == true }
}

internal fun ScanGame.matchesDossierQuery(query: String): Boolean =
    matchesDossierQuery(query, title, metadataTitle) || titles.aliases.any { it.contains(query.trim(), ignoreCase = true) }
