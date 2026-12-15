package com.tyranor.next.ui.settings

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.ExternalEngineLauncher
import com.tyranor.next.core.engine.external.ExternalEngineUpdate
import com.tyranor.next.core.engine.external.ExternalEngineUpdateChecker
import com.tyranor.next.core.engine.external.QlieExternalEngineModule
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.QlieSettings
import com.tyranor.next.theme.DialogItemSurface
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.PageTextColor
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppNavItem
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.ArrowPreference
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.NoRippleTextButton
import com.tyranor.next.ui.common.SwitchPreference
import com.tyranor.next.ui.common.TopBarIcon
import com.tyranor.next.ui.common.motion.ExpandVisibility
import com.tyranor.next.ui.common.motion.PressSquishDefaults
import com.tyranor.next.ui.common.motion.breathing
import com.tyranor.next.ui.common.motion.pressSquish
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import com.tyranor.next.ui.common.notice.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.io.FileInputStream

@Composable
internal fun QlieSettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(EngineSettingsStore.loadQlie(context)) }
    var importingFont by remember { mutableStateOf(false) }
    var importingSystemData by remember { mutableStateOf(false) }
    var moduleReady by remember {
        mutableStateOf(ExternalEngineLauncher.checkInstallation(context, QlieExternalEngineModule) == null)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        moduleReady = ExternalEngineLauncher.checkInstallation(context, QlieExternalEngineModule) == null
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val moduleUpdate by produceState<ExternalEngineUpdate?>(null, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            value = ExternalEngineUpdateChecker.check(context, QlieExternalEngineModule)
        }
    }

    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !importingFont) {
            importingFont = true
            scope.launch {
                try {
                    val path = resolveQlieFontPath(context, uri)
                    if (path != null) {
                        settings = settings.copy(fontFile = path)
                    } else {
                        AppNotice.makeText(
                            context,
                            R.string.engine_settings_yuris_font_path_unavailable,
                            Toast.LENGTH_SHORT,
                            AppNotice.Kind.Failure,
                        ).show()
                    }
                } finally {
                    importingFont = false
                }
            }
        }
    }

    val systemDataPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !importingSystemData) {
            importingSystemData = true
            scope.launch {
                try {
                    val path = resolveQlieSystemDataPath(context, uri)
                    if (path != null) {
                        settings = settings.copy(pcSystemDataFile = path)
                    } else {
                        AppNotice.makeText(
                            context,
                            R.string.engine_settings_qlie_system_data_invalid,
                            Toast.LENGTH_SHORT,
                            AppNotice.Kind.Failure,
                        ).show()
                    }
                } finally {
                    importingSystemData = false
                }
            }
        }
    }

    MiuixSettingsTheme {
        Scaffold(
            modifier = Modifier.skipEntranceOnDrag(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                AppSecondaryTopBar(
                    title = stringResource(R.string.engine_settings_qlie_title),
                    background = Color.Transparent,
                    contentColor = PageTextColor,
                    trailing = {
                        TopBarIcon(
                            painterResource(R.drawable.ic_save),
                            stringResource(R.string.engine_settings_save_content_description),
                            MiuixTheme.colorScheme.primary,
                        ) {
                            if (importingFont || importingSystemData) return@TopBarIcon
                            EngineSettingsStore.saveQlie(context, settings)
                            AppNotice.makeText(
                                context,
                                R.string.engine_settings_saved,
                                Toast.LENGTH_SHORT,
                                kind = AppNotice.Kind.Success,
                            ).show()
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(top = padding.calculateTopPadding()),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Box(Modifier.staggeredEntrance(0)) {
                        EngineCard(stringResource(R.string.engine_settings_qlie_card)) {
                            ExternalHostStatusRow(installed = moduleReady, update = moduleUpdate)
                            ExpandVisibility(!moduleReady || moduleUpdate != null) {
                                val actionLabel = if (moduleUpdate != null) {
                                    R.string.engine_module_download_latest
                                } else {
                                    R.string.engine_settings_impacto_module_get
                                }
                                NoRippleTextButton(
                                    text = stringResource(actionLabel),
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                    onClick = {
                                        val opened = moduleUpdate?.let {
                                            ExternalEngineLauncher.openInstallPage(context, it.releasesUrl)
                                        } ?: ExternalEngineLauncher.openInstallPage(context, QlieExternalEngineModule)
                                        if (!opened) {
                                            AppNotice.makeText(
                                                context,
                                                R.string.engine_open_download_failed,
                                                Toast.LENGTH_SHORT,
                                                kind = AppNotice.Kind.Failure,
                                            ).show()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                item {
                    Box(Modifier.staggeredEntrance(1)) {
                        EngineCard(stringResource(R.string.engine_settings_qlie_runtime)) {
                            QlieSettingsRows(
                                settings = settings,
                                global = null,
                                importingFont = importingFont,
                                importingSystemData = importingSystemData,
                                onPickFont = { if (!importingFont) fontPicker.launch("*/*") },
                                onPickSystemData = {
                                    if (!importingSystemData) systemDataPicker.launch(arrayOf("*/*"))
                                },
                                onChange = { settings = it },
                            )
                            Text(
                                stringResource(R.string.external_qlie_settings_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 全局页与单游戏页共用；[global] 非空表示单游戏覆盖模式。 */
@Composable
internal fun QlieSettingsRows(
    settings: QlieSettings,
    global: QlieSettings? = null,
    importingFont: Boolean = false,
    importingSystemData: Boolean = false,
    onPickFont: () -> Unit,
    onPickSystemData: () -> Unit,
    onChange: (QlieSettings) -> Unit,
) {
    val base = (global ?: QlieSettings.Defaults).withFallback(QlieSettings.Defaults)
    val isOverride = global != null
    val unlockEffective = (settings.unlockGalleryLogs ?: base.unlockGalleryLogs) == true

    QlieSwitch(
        label = R.string.engine_settings_qlie_external_save,
        value = settings.externalSaveRedirect,
        base = base.externalSaveRedirect == true,
        isOverride = isOverride,
    ) { onChange(settings.copy(externalSaveRedirect = it)) }

    QlieSwitch(
        label = R.string.engine_settings_qlie_floating_controls,
        value = settings.floatingControls,
        base = base.floatingControls != false,
        isOverride = isOverride,
    ) { onChange(settings.copy(floatingControls = it)) }

    QlieSwitch(
        label = R.string.engine_settings_qlie_audio,
        value = settings.audio,
        base = base.audio != false,
        isOverride = isOverride,
    ) { onChange(settings.copy(audio = it)) }

    QlieSwitch(
        label = R.string.engine_settings_qlie_unlock_gallery,
        value = settings.unlockGalleryLogs,
        base = base.unlockGalleryLogs == true,
        isOverride = isOverride,
    ) { onChange(settings.copy(unlockGalleryLogs = it)) }

    QlieSystemDataPreference(
        label = stringResource(R.string.engine_settings_qlie_system_data),
        noneLabel = stringResource(R.string.engine_settings_qlie_system_data_none),
        pickLabel = stringResource(R.string.engine_settings_qlie_system_data_pick),
        globalValue = base.pcSystemDataFile.orEmpty(),
        value = settings.pcSystemDataFile,
        isOverride = isOverride,
        enabled = unlockEffective && !importingSystemData,
        importing = importingSystemData,
        onSet = { onChange(settings.copy(pcSystemDataFile = it)) },
        onPick = onPickSystemData,
    )

    if (isOverride) {
        OverrideFontPreference(
            label = stringResource(R.string.engine_settings_qlie_font),
            globalValue = base.fontFile.orEmpty(),
            override = settings.fontFile,
            followGameDefaultLabel = stringResource(R.string.engine_settings_qlie_font_none),
            onSet = { onChange(settings.copy(fontFile = it)) },
            onPick = onPickFont,
            enabled = !importingFont,
        )
    } else {
        FontPreference(
            label = stringResource(R.string.engine_settings_qlie_font),
            value = settings.fontFile.orEmpty()
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .ifBlank { stringResource(R.string.engine_settings_qlie_font_none) },
            followLabel = stringResource(R.string.engine_settings_qlie_font_none),
            onFollow = { if (!importingFont) onChange(settings.copy(fontFile = "")) },
            onPick = onPickFont,
            enabled = !importingFont,
        )
    }
}

@Composable
private fun QlieSystemDataPreference(
    label: String,
    noneLabel: String,
    pickLabel: String,
    globalValue: String,
    value: String?,
    isOverride: Boolean,
    enabled: Boolean,
    importing: Boolean,
    onSet: (String?) -> Unit,
    onPick: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val globalLabel = globalValue.substringAfterLast('/').substringAfterLast('\\').ifBlank { noneLabel }
    val summary = if (isOverride) {
        when {
            value == null -> stringResource(R.string.engine_settings_follow_global_with_value, globalLabel)
            value.isEmpty() -> noneLabel
            else -> value.substringAfterLast('/').substringAfterLast('\\')
        }
    } else {
        value.orEmpty().substringAfterLast('/').substringAfterLast('\\').ifBlank { noneLabel }
    }
    ArrowPreference(
        title = label,
        summary = summary,
        modifier = Modifier.breathing(active = importing, minAlpha = 0.6f),
        enabled = enabled,
        onClick = { if (enabled) open = true },
    )
    if (open) {
        AppAlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isOverride) {
                        AppNavItem(
                            title = stringResource(R.string.engine_settings_follow_global_with_value, globalLabel),
                            showLeadingIcon = false,
                            containerColor = DialogItemSurface,
                            showArrow = false,
                            indication = null,
                        ) {
                            onSet(null)
                            open = false
                        }
                    }
                    AppNavItem(
                        title = noneLabel,
                        showLeadingIcon = false,
                        containerColor = DialogItemSurface,
                        showArrow = false,
                        indication = null,
                    ) {
                        onSet("")
                        open = false
                    }
                    AppNavItem(
                        title = pickLabel,
                        showLeadingIcon = false,
                        containerColor = DialogItemSurface,
                        showArrow = false,
                        indication = null,
                    ) {
                        open = false
                        onPick()
                    }
                }
            },
            actions = listOf(
                DialogActionButton(stringResource(R.string.common_cancel), DialogActionRole.Cancel) { open = false },
            ),
        )
    }
}

@Composable
private fun QlieSwitch(
    @StringRes label: Int,
    value: Boolean?,
    base: Boolean,
    isOverride: Boolean,
    onChange: (Boolean?) -> Unit,
) {
    val title = stringResource(label)
    if (isOverride) {
        OverrideSwitch(title, base, value, onSet = onChange)
    } else {
        SwitchPreference(
            modifier = Modifier.pressSquish(scale = PressSquishDefaults.RowScale),
            title = title,
            checked = value ?: base,
            onCheckedChange = onChange,
        )
    }
}

private const val MAX_QLIE_FILE_BYTES = 32L * 1024L * 1024L
private const val QLIE_SYSTEM_DATA_HEADER_LEN = 28
private val QLIE_SYSTEM_DATA_TAG = byteArrayOf(0x4e, 0x4d, 0x32, 0xfd.toByte())
private val QLIE_SYSTEM_DATA_SIGNATURE = "IMOSYSDATA12".toByteArray(Charsets.US_ASCII)

/**
 * 解析并校验 QLIE 自定义字体：须位于 `/storage/` 共享存储、大小 ≤ 32 MiB 且带 SFNT/TTC 魔数
 * （与宿主 `QlieFontStore` 保持同一门槛，避免选择无效文件后启动时被宿主静默回退）。
 */
internal suspend fun resolveQlieFontPath(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    val raw = resolveYurisFontPath(context, uri) ?: return@withContext null
    val normalized = QlieSettings.normalizePath(raw)
    if (normalized.isEmpty()) return@withContext null
    val file = runCatching { File(normalized).canonicalFile }.getOrNull() ?: return@withContext null
    if (!file.path.startsWith("/storage/") || !QlieExternalEngineModule.isValidGameDirectory(file.path) ||
        !file.isFile || !file.canRead()
    ) return@withContext null
    val size = file.length()
    if (size <= 0L || size > MAX_QLIE_FILE_BYTES) return@withContext null
    val head = readFileHeader(file, 4) ?: return@withContext null
    if (head.size < 4 || !isSupportedQlieFontHeader(head)) return@withContext null
    normalized
}

/**
 * 解析并校验通过 SAF 选中的 PC 版 `SystemData.dat`：须位于 `/storage/` 共享存储、
 * 大小 `28..32 MiB` 且带原生 `IMOSYSDATA12` 封包头（与宿主 `QlieOverlayStore` 对齐）。
 */
internal suspend fun resolveQlieSystemDataPath(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    val raw = resolveYurisFontPath(context, uri) ?: return@withContext null
    val normalized = QlieSettings.normalizePath(raw)
    if (normalized.isEmpty()) return@withContext null
    val file = runCatching { File(normalized).canonicalFile }.getOrNull() ?: return@withContext null
    if (!file.path.startsWith("/storage/") || !QlieExternalEngineModule.isValidGameDirectory(file.path) ||
        !file.isFile || !file.canRead()
    ) return@withContext null
    val size = file.length()
    if (size < QLIE_SYSTEM_DATA_HEADER_LEN.toLong() || size > MAX_QLIE_FILE_BYTES) return@withContext null
    val head = readFileHeader(file, QLIE_SYSTEM_DATA_HEADER_LEN) ?: return@withContext null
    if (!isNativeQlieSystemDataHeader(head)) return@withContext null
    normalized
}

internal fun isNativeQlieSystemDataHeader(head: ByteArray, length: Int = head.size): Boolean {
    if (length < QLIE_SYSTEM_DATA_HEADER_LEN || head.size < QLIE_SYSTEM_DATA_HEADER_LEN) return false
    for (i in QLIE_SYSTEM_DATA_TAG.indices) {
        if (head[i] != QLIE_SYSTEM_DATA_TAG[i]) return false
    }
    var sigEnd = 12
    while (sigEnd < QLIE_SYSTEM_DATA_HEADER_LEN && head[sigEnd] != 0.toByte()) sigEnd++
    if (sigEnd - 12 != QLIE_SYSTEM_DATA_SIGNATURE.size) return false
    for (i in QLIE_SYSTEM_DATA_SIGNATURE.indices) {
        if (head[12 + i] != QLIE_SYSTEM_DATA_SIGNATURE[i]) return false
    }
    return true
}

private fun readFileHeader(file: File, count: Int): ByteArray? = runCatching {
    val head = ByteArray(count)
    FileInputStream(file).use { stream ->
        var offset = 0
        while (offset < count) {
            val n = stream.read(head, offset, count - offset)
            if (n < 0) break
            offset += n
        }
        if (offset < count) null else head
    }
}.getOrNull()

private fun isSupportedQlieFontHeader(head: ByteArray): Boolean {
    if (head.size < 4) return false
    if (head[0].toInt() == 0 && head[1].toInt() == 1 && head[2].toInt() == 0 && head[3].toInt() == 0) return true
    val tag = String(head, 0, 4, Charsets.ISO_8859_1)
    return tag == "true" || tag == "OTTO" || tag == "ttcf"
}
