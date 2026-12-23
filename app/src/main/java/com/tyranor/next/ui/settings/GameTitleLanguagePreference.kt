package com.tyranor.next.ui.settings

import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.tyranor.next.R
import com.tyranor.next.core.cover.CoverScrapeTaskManager
import com.tyranor.next.core.cover.ScrapeMode
import com.tyranor.next.core.game.model.GameTitleLanguage
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.LocalTitleLanguage
import com.tyranor.next.ui.common.OverlayDropdownPreference
import com.tyranor.next.ui.common.collectSettingAsState
import com.tyranor.next.ui.common.notice.AppNotice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GameTitleLanguage.label() = stringResource(when (this) {
    GameTitleLanguage.ORIGINAL -> R.string.titles_original
    GameTitleLanguage.APP -> R.string.titles_follow_app
    GameTitleLanguage.SIMPLIFIED -> R.string.settings_language_zh
    GameTitleLanguage.TRADITIONAL -> R.string.titles_traditional
    GameTitleLanguage.JAPANESE -> R.string.settings_language_ja
    GameTitleLanguage.ENGLISH -> R.string.settings_language_en
    GameTitleLanguage.LATIN -> R.string.titles_latin
})

@Composable
internal fun GameTitleLanguagePreference() {
    val context = LocalContext.current
    val selected by AppSettingsStore.gameTitleLanguageState.collectSettingAsState()
    val choices = GameTitleLanguage.entries
    OverlayDropdownPreference(
        title = stringResource(R.string.titles_language),
        items = choices.map { it.label() },
        selectedIndex = choices.indexOf(selected ?: GameTitleLanguage.ORIGINAL),
        onSelectedIndexChange = { index ->
            if (choices[index] != selected) {
                AppSettingsStore.setGameTitleLanguage(context, choices[index])
            }
        },
    )
}

/** Only settings can offer a lookup. Neither a database upgrade nor a language change starts a job. */
@Composable
internal fun MissingGameTitlesPrompt() {
    val context = LocalContext.current
    val language = LocalTitleLanguage.current ?: return
    if (language !in GameTitleLanguage.translations) return
    var missing by remember(language) { mutableStateOf(emptyList<ScanGame>()) }
    LaunchedEffect(language) {
        if (AppSettingsStore.hasPromptedForTitles(context, language)) return@LaunchedEffect
        missing = try {
            withContext(Dispatchers.IO) {
                GameLibraryFacade.loadGames(context).filter { game ->
                    game.titles.language == null && game.titles.custom == null && game.titles.missing(language)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed preflight must not break the settings screen or consume the prompt.
            emptyList()
        }
    }
    if (missing.isEmpty()) return
    fun dismiss() {
        AppSettingsStore.markPromptedForTitles(context, language)
        missing = emptyList()
    }
    AppAlertDialog(
        onDismissRequest = ::dismiss,
        onLockDismiss = { missing = emptyList() },
        title = { Text(stringResource(R.string.titles_fill), style = MaterialTheme.typography.titleMedium) },
        text = { Text(stringResource(R.string.titles_prompt, missing.size, language.label()), style = MaterialTheme.typography.bodyMedium) },
        actions = listOf(
            DialogActionButton(
                text = stringResource(R.string.titles_fill), role = DialogActionRole.Primary,
                onClick = {
                    if (CoverScrapeTaskManager.start(context, missing, ScrapeMode.MISSING_TITLES)) dismiss()
                    else AppNotice.makeText(context, R.string.game_batch_scraping_running, Toast.LENGTH_SHORT, AppNotice.Kind.Limit).show()
                },
            ),
            DialogActionButton(text = stringResource(R.string.titles_later), role = DialogActionRole.Cancel, onClick = ::dismiss),
        ),
    )
}
