package com.tyranor.next.ui.dossier

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.game.dossier.DossierError
import com.tyranor.next.core.game.dossier.DossierField
import com.tyranor.next.core.game.dossier.DossierLinkPreview
import com.tyranor.next.core.game.dossier.DossierResult
import com.tyranor.next.core.game.dossier.DossierSide
import com.tyranor.next.core.game.dossier.GameDossierCandidate
import com.tyranor.next.core.game.dossier.GameDossiers
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.ui.common.LocalTitleLanguage
import com.tyranor.next.ui.common.libraryTitle
import com.tyranor.next.theme.SecondaryTextColor
import com.tyranor.next.theme.TextColor
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppNavItem
import com.tyranor.next.ui.common.AppRadioRow
import com.tyranor.next.ui.common.AppSearchField
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.NoIndication
import com.tyranor.next.ui.common.dialogListHeight
import com.tyranor.next.ui.common.motion.BlurCrossfade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 游戏管理里的「关联档案」：先选档案，再核对并确认。书页与弹窗共用同一流程。 */
@Composable
internal fun GameDossierLinkFlow(game: ScanGame, onDismiss: () -> Unit, onLinked: () -> Unit) {
    var selected by rememberSaveable(game.uri) { mutableStateOf<String?>(null) }
    when (val id = selected) {
        null -> DossierPickDialog(game, onDismiss = onDismiss, onPick = { selected = it })
        else -> DossierLinkConfirmDialog(id, game.uri, onDismiss = { selected = null }, onLinked = onLinked)
    }
}

@Composable
private fun DossierPickDialog(game: ScanGame, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    var query by rememberSaveable(game.uri) { mutableStateOf("") }
    var candidates by remember(game.uri) { mutableStateOf<List<GameDossierCandidate>?>(null) }
    var failed by remember(game.uri) { mutableStateOf(false) }
    var attempt by remember(game.uri) { mutableIntStateOf(0) }
    LaunchedEffect(context, game.uri, attempt) {
        failed = false
        try {
            candidates = GameDossiers.candidates(context, game.uri)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    val shown = candidates?.filter { it.dossier.game.matchesDossierQuery(query) }
    val message = when {
        failed -> R.string.dossier_load_failed
        shown == null -> R.string.common_loading
        candidates?.isEmpty() == true -> R.string.dossier_link_none
        shown.isEmpty() -> R.string.dossier_no_match
        else -> null
    }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dossier_link_title), style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DossierText(stringResource(R.string.dossier_link_pick_hint), SecondaryTextColor)
                DossierSearch(query) { query = it }
                DossierChoices(message) {
                    items(shown.orEmpty(), key = { it.dossier.id }) { candidate ->
                        AppNavItem(
                            title = candidate.dossier.game.libraryTitle(),
                            titleMaxLines = 2,
                            summary = dossierSummary(candidate.dossier, candidate.pathMissing, candidate.match),
                            leadingIcon = R.drawable.ic_font_bookmark,
                            indication = null,
                            onClick = { onPick(candidate.dossier.id) },
                        )
                    }
                }
            }
        },
        actions = listOfNotNull(
            DialogActionButton(
                stringResource(R.string.common_retry), DialogActionRole.Primary, onClick = { attempt++ },
            ).takeIf { failed },
            DialogActionButton(
                stringResource(R.string.common_cancel), DialogActionRole.Cancel, onClick = onDismiss,
            ),
        ),
    )
}

/** 「游戏档案」页的「关联到游戏」：选择库中的一款游戏。 */
@Composable
internal fun DossierGamePickDialog(
    games: List<ScanGame>,
    onDismiss: () -> Unit,
    onPick: (ScanGame) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = games.filter { it.matchesDossierQuery(query) }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dossier_pick_game_title), style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DossierSearch(query, R.string.game_search_content_description) { query = it }
                DossierChoices(R.string.dossier_pick_game_empty.takeIf { shown.isEmpty() }) {
                    items(shown, key = { it.uri }) { game ->
                        AppNavItem(
                            title = game.libraryTitle(),
                            titleMaxLines = 2,
                            summary = dossierEngineName(game.engine),
                            leadingIcon = R.drawable.ic_game,
                            indication = null,
                            onClick = { onPick(game) },
                        )
                    }
                }
            }
        },
        actions = listOf(
            DialogActionButton(
                stringResource(R.string.common_cancel), DialogActionRole.Cancel, onClick = onDismiss,
            ),
        ),
    )
}

/** 关联前的核对：列出将恢复的内容；两边都有的数据逐项选择，选完才能确认。 */
@Composable
internal fun DossierLinkConfirmDialog(
    dossierId: String,
    gameUri: String,
    onDismiss: () -> Unit,
    onLinked: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestOnLinked by rememberUpdatedState(onLinked)
    var preview by remember(dossierId, gameUri) { mutableStateOf<DossierResult<DossierLinkPreview>?>(null) }
    var choices by remember(dossierId, gameUri) { mutableStateOf(emptyMap<DossierField, DossierSide>()) }
    var linking by remember { mutableStateOf(false) }
    LaunchedEffect(context, dossierId, gameUri) {
        preview = GameDossiers.preview(context.applicationContext, dossierId, gameUri)
    }
    val ready = (preview as? DossierResult.Success)?.value

    fun link() {
        if (linking || ready == null) return
        linking = true
        scope.launch {
            val linked = try {
                GameDossiers.link(context.applicationContext, dossierId, gameUri, choices, ready.replacedId)
            } finally {
                linking = false
            }
            val committed = (linked as? DossierResult.Failure)?.error == DossierError.PARTIAL
            if (linked.announce(context, R.string.dossier_linked) || committed) latestOnLinked() else {
                // 状态可能已经变了，重新核对后再让用户决定。
                choices = emptyMap()
                preview = GameDossiers.preview(context.applicationContext, dossierId, gameUri)
            }
        }
    }

    AppAlertDialog(
        onDismissRequest = { if (!linking) onDismiss() },
        dismissEnabled = !linking,
        title = { Text(stringResource(R.string.dossier_link_title), style = MaterialTheme.typography.titleMedium) },
        text = {
            BlurCrossfade(targetState = preview, contentKey = { it?.javaClass }, label = "dossierPreview") { result ->
                when (result) {
                    null -> DossierText(stringResource(R.string.common_loading), SecondaryTextColor)
                    is DossierResult.Failure ->
                        DossierText(stringResource(result.error.message), MaterialTheme.colorScheme.error)
                    is DossierResult.Success -> LinkSummary(result.value, choices, enabled = !linking) { field, side ->
                        choices = choices + (field to side)
                    }
                }
            }
        },
        actions = listOf(
            DialogActionButton(
                text = stringResource(if (linking) R.string.dossier_linking else R.string.dossier_link_action),
                role = DialogActionRole.Primary,
                animateLabel = true,
                enabled = !linking && ready != null && ready.conflicts.all { it in choices },
                onClick = ::link,
            ),
            DialogActionButton(
                text = stringResource(R.string.common_cancel),
                role = DialogActionRole.Cancel,
                enabled = !linking,
                onClick = onDismiss,
            ),
        ),
        textScrollEnabled = true,
    )
}

@Composable
private fun LinkSummary(
    preview: DossierLinkPreview,
    choices: Map<DossierField, DossierSide>,
    enabled: Boolean,
    onChoose: (DossierField, DossierSide) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val dossierName = preview.dossierTitles.primary(preview.dossierTitle, LocalTitleLanguage.current)
        DossierText(stringResource(R.string.dossier_link_confirm, dossierName, preview.game.libraryTitle()))
        if (preview.engineDiffers) {
            DossierText(
                stringResource(
                    R.string.dossier_link_engine_differs,
                    dossierEngineName(preview.dossierEngine), dossierEngineName(preview.game.engine),
                ),
                MaterialTheme.colorScheme.error,
            )
        }
        if (preview.removesOldEntry) {
            DossierText(stringResource(R.string.dossier_link_removes_old_entry), SecondaryTextColor)
        }
        val separator = stringResource(R.string.dossier_field_separator)
        val restores = DossierField.entries.filter { it in preview.restores }.map { stringResource(it.label) }
        if (preview.dossierPlaytimeMillis > 0L) {
            val saved = dossierPlaytime(preview.dossierPlaytimeMillis)
            DossierText(
                if (preview.gamePlaytimeMillis > 0L) {
                    stringResource(
                        R.string.dossier_link_playtime_merge, saved, dossierPlaytime(preview.gamePlaytimeMillis),
                    )
                } else {
                    stringResource(R.string.dossier_link_playtime_restore, saved)
                },
            )
        }
        if (restores.isNotEmpty()) {
            DossierText(stringResource(R.string.dossier_link_restores, restores.joinToString(separator)))
        } else if (preview.conflicts.isEmpty() && preview.dossierPlaytimeMillis <= 0L) {
            DossierText(stringResource(R.string.dossier_link_nothing), SecondaryTextColor)
        }
        if (preview.savesHeld) DossierText(stringResource(R.string.dossier_link_saves_held), SecondaryTextColor)
        if (preview.conflicts.isNotEmpty()) {
            DossierText(stringResource(R.string.dossier_link_conflicts), modifier = Modifier.padding(top = 4.dp))
            for (field in DossierField.entries.filter { it in preview.conflicts }) {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(field.label),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = TextColor,
                    )
                    AppRadioRow(
                        selected = choices[field] == DossierSide.DOSSIER,
                        label = stringResource(R.string.dossier_link_use_dossier),
                        enabled = enabled,
                        onClick = { onChoose(field, DossierSide.DOSSIER) },
                    )
                    AppRadioRow(
                        selected = choices[field] == DossierSide.GAME,
                        label = stringResource(R.string.dossier_link_keep_game),
                        enabled = enabled,
                        onClick = { onChoose(field, DossierSide.GAME) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DossierSearch(
    query: String,
    label: Int = R.string.dossier_search,
    onQueryChange: (String) -> Unit,
) {
    // 弹窗正文内的输入框禁用点击反馈
    CompositionLocalProvider(LocalIndication provides NoIndication) {
        AppSearchField(
            query = query,
            onQueryChange = onQueryChange,
            leadingIcon = painterResource(R.drawable.ic_game_search),
            iconContentDescription = stringResource(label),
            textStyle = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun DossierChoices(message: Int?, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    BlurCrossfade(targetState = message, label = "dossierChoices") { shown ->
        if (shown != null) {
            DossierText(stringResource(shown), SecondaryTextColor)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().dialogListHeight(320.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun DossierText(text: String, color: Color = TextColor, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = MaterialTheme.typography.bodyMedium, color = color)
}
