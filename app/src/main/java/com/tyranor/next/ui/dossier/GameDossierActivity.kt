package com.tyranor.next.ui.dossier

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.tyranor.next.R
import com.tyranor.next.core.game.dossier.DossierError
import com.tyranor.next.core.game.dossier.DossierResult
import com.tyranor.next.core.game.dossier.GameDossier
import com.tyranor.next.core.game.dossier.GameDossierDetails
import com.tyranor.next.core.game.dossier.GameDossiers
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.displayTitle
import com.tyranor.next.ui.common.LocalTitleLanguage
import com.tyranor.next.ui.common.libraryTitle
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.PageSecondaryTextColor
import com.tyranor.next.theme.SecondaryTextColor
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppNavItem
import com.tyranor.next.ui.common.AppScreenActivity
import com.tyranor.next.ui.common.AppSearchField
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.ByteFormats
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.SlidingTabRow
import com.tyranor.next.ui.common.TimeFormats
import com.tyranor.next.ui.common.motion.BlurCrossfade
import com.tyranor.next.ui.common.motion.listItemMotion
import com.tyranor.next.ui.game.readerLanguages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 「游戏档案」页：查看、导出、关联和删除全部游戏档案，包括已移出游戏库或路径失效的游戏。 */
class GameDossierActivity : AppScreenActivity() {
    private val model by lazy { ViewModelProvider(this)[GameDossierViewModel::class.java] }
    private val saveZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        model.export(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setAppScreenContent {
            val preference = LocalTitleLanguage.current
            GameDossierScreen(model) { dossier ->
                model.exportTarget = dossier.id
                try {
                    saveZip.launch(exportFileName(dossier.game.displayTitle(preference)))
                } catch (_: ActivityNotFoundException) {
                    model.exportUnavailable()
                }
            }
        }
    }

    companion object {
        fun createIntent(context: Context) = Intent(context, GameDossierActivity::class.java)

        /** 游戏名可能含文件系统不接受的字符。 */
        internal fun exportFileName(title: String): String {
            val name = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim(' ', '.').take(80)
            return "${name.ifBlank { "game" }}.dossier.zip"
        }
    }
}

internal data class DossierLibraryState(
    val dossiers: List<GameDossier>? = null,
    val games: List<ScanGame> = emptyList(),
    val missing: Set<String> = emptySet(),
    val failed: Boolean = false,
    val busy: Boolean = false,
    val outcome: DossierOutcome? = null,
)

/** 一次操作的结果，由页面提示后消费。 */
internal data class DossierOutcome(val result: DossierResult<Unit>, val success: Int, val storageFailure: Int)

internal class GameDossierViewModel(
    application: Application,
    private val saved: SavedStateHandle,
) : AndroidViewModel(application) {
    private val app = application
    private val mutableState = MutableStateFlow(DossierLibraryState())
    val state: StateFlow<DossierLibraryState> = mutableState.asStateFlow()
    private var loading: Job? = null

    /** 选择保存位置期间进程可能被回收，导出目标随实例状态保留。 */
    var exportTarget: String?
        get() = saved[EXPORT_TARGET]
        set(value) { saved[EXPORT_TARGET] = value }

    init {
        // 首个值即初次加载；之后库内容变化（重扫、关联、封面更新）时刷新。
        viewModelScope.launch { GameLibraryFacade.libraryRevision.collect { load() } }
    }

    fun load() {
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                val dossiers = GameDossiers.list(app)
                val games = withContext(Dispatchers.IO) { GameLibraryFacade.loadGames(app) }
                mutableState.update { it.copy(dossiers = dossiers, games = games, failed = false) }
                val missing = GameDossiers.missingPaths(app, dossiers)
                mutableState.update { it.copy(missing = missing) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.update { it.copy(failed = true) }
            }
        }
    }

    fun unlink(id: String) = operate(R.string.dossier_unlinked) { GameDossiers.unlink(app, id) }

    fun delete(id: String) = operate(R.string.dossier_deleted) { GameDossiers.delete(app, id) }

    fun export(destination: Uri?) {
        val id = exportTarget
        exportTarget = null
        if (id == null || destination == null) return
        operate(R.string.dossier_exported, R.string.dossier_error_export) { GameDossiers.export(app, id, destination) }
    }

    fun exportUnavailable() {
        exportTarget = null
        val failure = DossierResult.Failure(DossierError.STORAGE)
        mutableState.update {
            it.copy(outcome = DossierOutcome(failure, R.string.dossier_exported, R.string.dossier_error_export))
        }
    }

    private fun operate(
        success: Int,
        storageFailure: Int = R.string.dossier_error_storage,
        action: suspend () -> DossierResult<Unit>,
    ) {
        if (state.value.busy) return
        mutableState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val outcome = DossierOutcome(action(), success, storageFailure)
                mutableState.update { it.copy(outcome = outcome) }
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }

    fun consume(outcome: DossierOutcome) {
        mutableState.update { if (it.outcome === outcome) it.copy(outcome = null) else it }
    }

    private companion object {
        const val EXPORT_TARGET = "export_target"
    }
}

private enum class DossierFilter(val label: Int) {
    ALL(R.string.dossier_tab_all),
    DETACHED(R.string.dossier_tab_detached),
    LINKED(R.string.dossier_tab_linked);

    fun accepts(dossier: GameDossier): Boolean = when (this) {
        ALL -> true
        DETACHED -> !dossier.linked
        LINKED -> dossier.linked
    }
}

/** 详情页上打开的下一步；进程重建后只保留所选档案，重新从详情开始。 */
private enum class DossierStep { DETAILS, PICK_GAME, CONFIRM_LINK, UNLINK, DELETE }

@Composable
private fun GameDossierScreen(model: GameDossierViewModel, onExport: (GameDossier) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var filterIndex by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var step by remember { mutableStateOf(DossierStep.DETAILS) }
    var target by remember { mutableStateOf<ScanGame?>(null) }
    val filter = DossierFilter.entries[filterIndex]
    val shown = state.dossiers.orEmpty().filter {
        filter.accepts(it) && it.game.matchesDossierQuery(query)
    }
    val message = when {
        state.failed -> R.string.dossier_load_failed
        state.dossiers == null -> R.string.common_loading
        shown.isNotEmpty() -> null
        query.isNotBlank() -> R.string.dossier_no_match
        filter == DossierFilter.DETACHED -> R.string.dossier_empty_detached
        else -> R.string.dossier_empty
    }
    fun close() {
        selectedId = null
        step = DossierStep.DETAILS
        target = null
    }

    LaunchedEffect(state.outcome) {
        val outcome = state.outcome ?: return@LaunchedEffect
        outcome.result.announce(context, outcome.success, outcome.storageFailure)
        model.consume(outcome)
    }

    MiuixSettingsTheme {
        MiuixScaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            topBar = { AppSecondaryTopBar(title = stringResource(R.string.dossier_library_title)) },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).navigationBarsPadding(),
            ) {
                Column(
                    Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppSearchField(
                        query = query,
                        onQueryChange = { query = it },
                        leadingIcon = painterResource(R.drawable.ic_game_search),
                        iconContentDescription = stringResource(R.string.dossier_search),
                    )
                    SlidingTabRow(
                        tabs = DossierFilter.entries.map { stringResource(it.label) },
                        selectedIndex = filterIndex,
                        onTabSelected = { filterIndex = it },
                    )
                }
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                ) {
                    item(key = "status") {
                        BlurCrossfade(targetState = message, label = "dossierStatus") { shownMessage ->
                            if (shownMessage != null) {
                                DossierText(
                                    stringResource(shownMessage), PageSecondaryTextColor, Modifier.padding(top = 8.dp),
                                )
                            }
                        }
                    }
                    items(shown, key = { it.id }) { dossier ->
                        AppNavItem(
                            modifier = Modifier.then(listItemMotion()).padding(top = 8.dp),
                            title = dossier.game.libraryTitle(),
                            titleMaxLines = 2,
                            summary = dossierSummary(dossier, dossier.id in state.missing),
                            leadingIcon = R.drawable.ic_font_bookmark,
                            leadingIconTint = MiuixTheme.colorScheme.primary,
                            onClick = { selectedId = dossier.id },
                        )
                    }
                }
            }
        }
    }

    val selected = state.dossiers?.firstOrNull { it.id == selectedId } ?: return
    when (step) {
        DossierStep.DETAILS -> DossierDetailsDialog(
            dossier = selected,
            missing = selected.id in state.missing,
            enabled = !state.busy,
            onDismiss = ::close,
            onExport = { onExport(selected) },
            onStep = { step = it },
        )
        DossierStep.PICK_GAME -> DossierGamePickDialog(
            games = state.games.filter { it.uri != selected.game.uri || !selected.linked },
            onDismiss = { step = DossierStep.DETAILS },
            onPick = {
                target = it
                step = DossierStep.CONFIRM_LINK
            },
        )
        DossierStep.CONFIRM_LINK -> target?.let { game ->
            DossierLinkConfirmDialog(
                selected.id, game.uri, onDismiss = { step = DossierStep.PICK_GAME }, onLinked = ::close,
            )
        }
        DossierStep.UNLINK -> DossierConfirmDialog(
            title = R.string.dossier_unlink,
            message = stringResource(R.string.dossier_unlink_message, selected.game.libraryTitle()),
            onDismiss = { step = DossierStep.DETAILS },
        ) {
            model.unlink(selected.id)
            close()
        }
        DossierStep.DELETE -> DossierConfirmDialog(
            title = R.string.dossier_delete,
            message = stringResource(R.string.dossier_delete_message, selected.game.libraryTitle()),
            onDismiss = { step = DossierStep.DETAILS },
        ) {
            model.delete(selected.id)
            close()
        }
    }
}

@Composable
private fun DossierConfirmDialog(title: Int, message: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title), style = MaterialTheme.typography.titleMedium) },
        text = { DossierText(message) },
        actions = listOf(
            DialogActionButton(
                stringResource(title), DialogActionRole.Danger, closeBeforeClick = true, onClick = onConfirm,
            ),
            DialogActionButton(stringResource(R.string.common_cancel), DialogActionRole.Cancel, onClick = onDismiss),
        ),
        textScrollEnabled = true,
    )
}

@Composable
private fun DossierDetailsDialog(
    dossier: GameDossier,
    missing: Boolean,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onExport: () -> Unit,
    onStep: (DossierStep) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    var details by remember(dossier) { mutableStateOf<DossierResult<GameDossierDetails>?>(null) }
    LaunchedEffect(context, dossier) { details = GameDossiers.details(context, dossier.id) }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dossier.game.libraryTitle(), style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DossierText(dossierSummary(dossier, missing), SecondaryTextColor)
                BlurCrossfade(targetState = details, contentKey = { it?.javaClass }, label = "dossierDetails") { result ->
                    when (result) {
                        null -> DossierText(stringResource(R.string.common_loading), SecondaryTextColor)
                        is DossierResult.Failure ->
                            DossierText(stringResource(result.error.message), MaterialTheme.colorScheme.error)
                        is DossierResult.Success -> DossierText(detailLines(result.value).joinToString("\n"))
                    }
                }
                AppNavItem(
                    title = stringResource(R.string.dossier_export),
                    summary = stringResource(R.string.dossier_export_summary),
                    leadingIcon = R.drawable.ic_diagnostics_export,
                    showArrow = false,
                    indication = null,
                    onClick = if (enabled) onExport else null,
                )
                if (!dossier.linked || missing) {
                    AppNavItem(
                        title = stringResource(R.string.dossier_link_to_game),
                        summary = stringResource(R.string.dossier_link_to_game_summary),
                        leadingIcon = R.drawable.ic_game,
                        indication = null,
                        onClick = if (enabled) ({ onStep(DossierStep.PICK_GAME) }) else null,
                    )
                }
                if (dossier.linked) {
                    AppNavItem(
                        title = stringResource(R.string.dossier_unlink),
                        summary = stringResource(R.string.dossier_unlink_summary),
                        leadingIcon = R.drawable.ic_font_bookmark,
                        indication = null,
                        onClick = if (enabled) ({ onStep(DossierStep.UNLINK) }) else null,
                    )
                }
            }
        },
        actions = listOfNotNull(
            if (dossier.linked) null else DialogActionButton(
                stringResource(R.string.dossier_delete), DialogActionRole.Danger, enabled = enabled,
            ) { onStep(DossierStep.DELETE) },
            DialogActionButton(stringResource(R.string.common_close), DialogActionRole.Cancel, onClick = onDismiss),
        ),
        textScrollEnabled = true,
    )
}

@Composable
private fun detailLines(details: GameDossierDetails): List<String> {
    val dossier = details.dossier
    val game = dossier.game
    val history = details.history
    val languages = readerLanguages()
    return listOfNotNull(
        stringResource(if (dossier.linked) R.string.dossier_detail_path else R.string.dossier_detail_last_path, game.uri),
        if (history.totalMillis > 0L) {
            stringResource(R.string.dossier_detail_playtime, dossierPlaytime(history.totalMillis), history.sessions.size)
        } else {
            null
        },
        maxOf(history.lastPlayedAt, game.openTime).takeIf { it > 0L }
            ?.let { stringResource(R.string.dossier_detail_last_played, TimeFormats.formatDateTime(it)) },
        details.settingCount.takeIf { it > 0 }?.let { stringResource(R.string.dossier_detail_settings, it) },
        game.launchFile?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.dossier_detail_launch_file, it) },
        details.saveCount.takeIf { it > 0 }?.let {
            stringResource(R.string.dossier_detail_saves, it, ByteFormats.formatBinarySize(details.saveBytes))
        },
        details.versionCount.takeIf { it > 0 }?.let { stringResource(R.string.dossier_detail_versions, it) },
        details.notes.text.length.takeIf { it > 0 }?.let { stringResource(R.string.dossier_detail_notes, it) },
        details.guide?.let { stringResource(R.string.dossier_detail_guide, it.fileName) },
        details.work?.tags?.map { it.name }?.take(MAX_TAGS)?.takeIf { it.isNotEmpty() }
            ?.let { stringResource(R.string.dossier_detail_tags, it.joinToString(stringResource(R.string.dossier_field_separator))) },
        details.work?.intro(languages)?.value,
        stringResource(R.string.dossier_detail_created, TimeFormats.formatDateTime(dossier.createdAt)),
        dossier.detachedAt?.let { stringResource(R.string.dossier_detail_detached, TimeFormats.formatDateTime(it)) },
        stringResource(R.string.dossier_detail_id, dossier.id),
    )
}

private const val MAX_TAGS = 12
