package com.tyranor.next.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tyranor.next.R
import com.tyranor.next.core.engine.krkrwgpu3.KrkrWgpu3DownloadStatus
import com.tyranor.next.core.engine.krkrwgpu3.KrkrWgpu3ImportResult
import com.tyranor.next.core.engine.krkrwgpu3.KrkrWgpu3KernelError
import com.tyranor.next.core.engine.krkrwgpu3.KrkrWgpu3KernelManager
import com.tyranor.next.core.engine.krkrwgpu3.KrkrWgpu3KernelRelease
import com.tyranor.next.core.engine.krkrwgpu3.KrkrWgpu3ReleasesResult
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.TopBarContentColor
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppScreenActivity
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.ArrowPreference
import com.tyranor.next.ui.common.BottomInsetSpacer
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.MotionLinearProgressIndicator
import com.tyranor.next.ui.common.NoRippleButton
import com.tyranor.next.ui.common.NoRippleTextButton
import com.tyranor.next.ui.common.motion.ProvideEntrance
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import com.tyranor.next.ui.common.notice.AppNotice
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

class KrkrWgpu3KernelActivity : AppScreenActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setAppScreenContent {
            ProvideEntrance { KrkrWgpu3KernelScreen() }
        }
    }

    companion object {
        fun createIntent(context: Context): Intent =
            Intent(context, KrkrWgpu3KernelActivity::class.java)
    }
}

/** Secondary page for viewing the latest three krkrwgpu3 kernels and switching kernels. */
@Composable
internal fun KrkrWgpu3KernelScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloadStatus by KrkrWgpu3KernelManager.downloadStatus.collectAsStateWithLifecycle()
    var state by remember { mutableStateOf(KrkrWgpu3KernelManager.currentState(context)) }
    var releases by remember { mutableStateOf<List<KrkrWgpu3KernelRelease>>(emptyList()) }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<KrkrWgpu3KernelError?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importingLocal by remember { mutableStateOf(false) }

    fun load() {
        if (loading && loaded) return
        loading = true
        loadError = null
        scope.launch {
            when (val result = KrkrWgpu3KernelManager.loadReleases(context)) {
                is KrkrWgpu3ReleasesResult.Success -> {
                    releases = result.releases
                    loadError = null
                    val active = KrkrWgpu3KernelManager.currentState(context).release
                    if (selectedTag == null || result.releases.none { it.tag == selectedTag }) {
                        selectedTag = active?.takeIf { tag -> result.releases.any { it.tag == tag } }
                            ?: result.releases.first().tag
                    }
                }
                is KrkrWgpu3ReleasesResult.Failed -> loadError = result.error
            }
            loading = false
            loaded = true
        }
    }

    LaunchedEffect(Unit) { load() }
    LaunchedEffect(downloadStatus) {
        if (downloadStatus !is KrkrWgpu3DownloadStatus.Downloading) {
            state = KrkrWgpu3KernelManager.currentState(context)
        }
    }

    val downloadInProgress = downloadStatus is KrkrWgpu3DownloadStatus.Downloading
    val selectedRelease = releases.firstOrNull { it.tag == selectedTag }
    val selectedActive = !state.local &&
        selectedRelease != null &&
        state.release == selectedRelease.tag &&
        state.sha256 == selectedRelease.sha256

    fun restoreBundled() {
        if (downloadInProgress || importingLocal) return
        if (!KrkrWgpu3KernelManager.useBundled(context)) {
            AppNotice.makeText(
                context,
                R.string.krkrwgpu3_kernel_restore_failed,
                Toast.LENGTH_SHORT,
                AppNotice.Kind.Failure,
            ).show()
            return
        }
        KrkrWgpu3KernelManager.clearFinishedStatus()
        state = KrkrWgpu3KernelManager.currentState(context)
        AppNotice.makeText(
            context,
            R.string.krkrwgpu3_kernel_restore_success,
            Toast.LENGTH_SHORT,
            AppNotice.Kind.Success,
        ).show()
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importingLocal = true
            scope.launch {
                try {
                    when (val result = KrkrWgpu3KernelManager.importLocalKernel(context, uri)) {
                        is KrkrWgpu3ImportResult.Success -> {
                            KrkrWgpu3KernelManager.clearFinishedStatus()
                            state = KrkrWgpu3KernelManager.currentState(context)
                            AppNotice.makeText(
                                context,
                                R.string.krkrwgpu3_kernel_import_success,
                                Toast.LENGTH_SHORT,
                                AppNotice.Kind.Success,
                            ).show()
                        }
                        is KrkrWgpu3ImportResult.Failed -> AppNotice.makeText(
                            context,
                            context.getString(result.error.messageRes()),
                            Toast.LENGTH_SHORT,
                            AppNotice.Kind.Failure,
                        ).show()
                    }
                } finally {
                    importingLocal = false
                }
            }
        }
    }

    val currentKernelLabel = when {
        state.local -> stringResource(
            R.string.krkrwgpu3_kernel_current_local,
            state.release.orEmpty(),
        )
        state.release == null -> stringResource(R.string.krkrwgpu3_kernel_current_builtin)
        else -> stringResource(
            R.string.krkrwgpu3_kernel_current_downloaded,
            state.release.orEmpty(),
        )
    }

    MiuixSettingsTheme {
        MiuixScaffold(
            modifier = Modifier.fillMaxSize().skipEntranceOnDrag(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                AppSecondaryTopBar(
                    title = stringResource(R.string.krkrwgpu3_kernel_entry),
                    background = Color.Transparent,
                    contentColor = TopBarContentColor,
                )
            },
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize()
                    .padding(horizontal = 12.dp)
                    .padding(top = innerPadding.calculateTopPadding()),
                contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Box(Modifier.staggeredEntrance(0)) {
                        EngineCard(stringResource(R.string.krkrwgpu3_kernel_current_title)) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    currentKernelLabel,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    stringResource(R.string.krkrwgpu3_kernel_note),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
                item {
                    Box(Modifier.staggeredEntrance(1)) {
                        EngineCard(
                            stringResource(R.string.krkrwgpu3_kernel_versions_title),
                            pressGroup = false,
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                when {
                                    !loaded || (loading && releases.isEmpty()) -> Text(
                                        stringResource(R.string.krkrwgpu3_kernel_loading),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                    )
                                    releases.isEmpty() -> Column(
                                        Modifier.fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 8.dp),
                                    ) {
                                        Text(
                                            stringResource(
                                                (loadError ?: KrkrWgpu3KernelError.NETWORK).messageRes(),
                                            ),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        NoRippleTextButton(
                                            text = stringResource(R.string.krkrwgpu3_kernel_retry),
                                            modifier = Modifier.align(Alignment.End),
                                            onClick = { load() },
                                        )
                                    }
                                    else -> releases.forEach { release ->
                                        KrkrWgpu3KernelReleaseRow(
                                            release = release,
                                            selected = selectedTag == release.tag,
                                            active = !state.local &&
                                                state.release == release.tag &&
                                                state.sha256 == release.sha256,
                                            enabled = !downloadInProgress && !importingLocal,
                                            onSelect = {
                                                selectedTag = release.tag
                                                KrkrWgpu3KernelManager.clearFinishedStatus()
                                            },
                                        )
                                    }
                                }
                                if (loaded || downloadStatus is KrkrWgpu3DownloadStatus.Downloading) {
                                    KrkrWgpu3KernelActionArea(
                                        downloadStatus = downloadStatus,
                                        selectedRelease = selectedRelease,
                                        selectedActive = selectedActive,
                                        onConfirm = {
                                            selectedRelease?.let {
                                                KrkrWgpu3KernelManager.startDownload(context, it)
                                            }
                                        },
                                        onCancel = { KrkrWgpu3KernelManager.cancelDownload() },
                                        onRestore = { restoreBundled() },
                                        actionsEnabled = !importingLocal,
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    Box(Modifier.staggeredEntrance(2)) {
                        EngineCard(
                            stringResource(R.string.krkrwgpu3_kernel_import_card_title),
                            pressGroup = false,
                        ) {
                            ArrowPreference(
                                title = stringResource(R.string.krkrwgpu3_kernel_import_entry),
                                summary = stringResource(
                                    if (importingLocal) R.string.krkrwgpu3_kernel_importing
                                    else R.string.krkrwgpu3_kernel_import_summary,
                                ),
                                enabled = !downloadInProgress && !importingLocal,
                                onClick = { showImportDialog = true },
                            )
                        }
                    }
                }
                item { BottomInsetSpacer() }
            }
        }
        if (showImportDialog) {
            AppAlertDialog(
                onDismissRequest = { showImportDialog = false },
                title = {
                    Text(
                        stringResource(R.string.krkrwgpu3_kernel_import_entry),
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                text = {
                    Text(
                        stringResource(R.string.krkrwgpu3_kernel_import_warning),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                actions = listOf(
                    DialogActionButton(
                        text = stringResource(R.string.common_confirm),
                        role = DialogActionRole.Primary,
                    ) {
                        showImportDialog = false
                        importLauncher.launch(arrayOf("*/*"))
                    },
                    DialogActionButton(
                        text = stringResource(R.string.common_cancel),
                        role = DialogActionRole.Cancel,
                    ) {
                        showImportDialog = false
                    },
                ),
            )
        }
    }
}

@Composable
private fun KrkrWgpu3KernelReleaseRow(
    release: KrkrWgpu3KernelRelease,
    selected: Boolean,
    active: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(enabled = enabled, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(release.tag, style = MaterialTheme.typography.titleSmall)
                if (active) {
                    Text(
                        stringResource(R.string.krkrwgpu3_kernel_active),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            Text(
                stringResource(R.string.krkrwgpu3_kernel_sha_label, release.sha256),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun KrkrWgpu3KernelActionArea(
    downloadStatus: KrkrWgpu3DownloadStatus,
    selectedRelease: KrkrWgpu3KernelRelease?,
    selectedActive: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onRestore: () -> Unit,
    actionsEnabled: Boolean,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (downloadStatus is KrkrWgpu3DownloadStatus.Downloading) {
            val percent = if (downloadStatus.totalBytes > 0) {
                ((downloadStatus.downloadedBytes * 100) / downloadStatus.totalBytes)
                    .toInt().coerceIn(0, 100)
            } else {
                null
            }
            Text(
                if (percent != null) {
                    stringResource(
                        R.string.krkrwgpu3_kernel_downloading_target_percent,
                        downloadStatus.release.tag,
                        percent,
                    )
                } else {
                    stringResource(
                        R.string.krkrwgpu3_kernel_downloading_target,
                        downloadStatus.release.tag,
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            MotionLinearProgressIndicator(
                progress = percent?.let { it / 100f },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            NoRippleButton(
                text = stringResource(R.string.krkrwgpu3_kernel_cancel_download),
                tonal = true,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                onClick = onCancel,
            )
        } else {
            if (downloadStatus is KrkrWgpu3DownloadStatus.Failed) {
                Text(
                    stringResource(downloadStatus.error.messageRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            } else if (downloadStatus is KrkrWgpu3DownloadStatus.Completed) {
                Text(
                    stringResource(
                        R.string.krkrwgpu3_kernel_switch_success,
                        downloadStatus.release,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            NoRippleButton(
                text = stringResource(R.string.common_confirm),
                enabled = actionsEnabled && selectedRelease != null && !selectedActive,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                onClick = onConfirm,
            )
            NoRippleButton(
                text = stringResource(R.string.krkrwgpu3_kernel_restore_builtin),
                enabled = actionsEnabled,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                onClick = onRestore,
            )
        }
    }
}

private fun KrkrWgpu3KernelError.messageRes(): Int = when (this) {
    KrkrWgpu3KernelError.NETWORK -> R.string.krkrwgpu3_kernel_error_network
    KrkrWgpu3KernelError.NO_RELEASES -> R.string.krkrwgpu3_kernel_no_releases
    KrkrWgpu3KernelError.DOWNLOAD_FAILED -> R.string.krkrwgpu3_kernel_error_download
    KrkrWgpu3KernelError.CHECKSUM_MISMATCH -> R.string.krkrwgpu3_kernel_error_checksum
    KrkrWgpu3KernelError.STORAGE -> R.string.krkrwgpu3_kernel_error_storage
    KrkrWgpu3KernelError.IMPORT_FAILED -> R.string.krkrwgpu3_kernel_import_failed
}
