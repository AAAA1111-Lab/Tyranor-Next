package com.tyranor.next.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.GraphicsCapabilities
import com.tyranor.next.core.settings.GraphicsFamily
import com.tyranor.next.theme.TopBarContentColor
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.SwitchPreference
import com.tyranor.next.ui.common.TopBarIcon
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import androidx.compose.foundation.layout.Box
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.launch
import com.tyranor.next.ui.common.notice.AppNotice

@Composable
internal fun ethornellNlsOptions(): List<Pair<String, String>> = listOf(
    EngineSettingsStore.ETHORNELL_NLS_AUTO to stringResource(R.string.common_auto),
    EngineSettingsStore.ETHORNELL_NLS_UTF8 to "UTF-8",
    EngineSettingsStore.ETHORNELL_NLS_GBK to "GBK / CP936",
    EngineSettingsStore.ETHORNELL_NLS_BIG5 to "Big5 / CP950",
    EngineSettingsStore.ETHORNELL_NLS_SJIS to "SJIS / CP932",
)

/**
 * 编辑 Ethornell 编码、文本渲染与字体，顶栏保存时统一写入偏好；字体文件先导入应用私有目录。
 * 导入在途禁用字体入口，并在结束或取消时恢复；用户开始拖动页面即停止未完成的入场。
 */
@Composable
internal fun EthornellSettingsScreen() {
    val context = LocalContext.current
    val family = GraphicsFamily.ETHORNELL
    var graphics by remember { mutableStateOf(EngineSettingsStore.getGraphicsSettings(context, family)) }
    var nls by remember { mutableStateOf(EngineSettingsStore.getEthornellNls(context)) }
    var textHidpi by remember { mutableStateOf(EngineSettingsStore.isEthornellTextHidpi(context)) }
    var font by remember { mutableStateOf(EngineSettingsStore.getEthornellFont(context)) }
    var importingFont by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !importingFont) {
            importingFont = true
            scope.launch {
                try {
                    val imported = FontImport.importToPrivate(context, uri)
                    if (imported != null) font = imported else AppNotice.makeText(context, R.string.ethornell_error_font, Toast.LENGTH_SHORT).show()
                } finally { importingFont = false }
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
                    title = stringResource(R.string.ethornell_settings_title),
                    background = Color.Transparent,
                    contentColor = TopBarContentColor,
                    trailing = {
                        TopBarIcon(painterResource(R.drawable.ic_save), stringResource(R.string.engine_settings_save_content_description), MiuixTheme.colorScheme.primary) {
                            EngineSettingsStore.setGraphicsSettings(context, family, graphics)
                            EngineSettingsStore.setEthornellNls(context, nls)
                            EngineSettingsStore.setEthornellTextHidpi(context, textHidpi)
                            EngineSettingsStore.setEthornellFont(context, font)
                            AppNotice.makeText(context, R.string.engine_settings_saved, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(top = padding.calculateTopPadding()),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    // 设置卡片随页面入场弹入（与其他引擎设置页的卡片同一节奏）
                    Box(Modifier.staggeredEntrance(0)) {
                    EngineCard("Ethornell / BGI") {
                        DropdownRow(stringResource(R.string.ethornell_nls_title), ethornellNlsOptions(), nls) { nls = it }
                        SwitchPreference(
                            title = stringResource(R.string.ethornell_text_hidpi_title),
                            summary = stringResource(R.string.ethornell_text_hidpi_summary),
                            checked = textHidpi,
                            onCheckedChange = { textHidpi = it },
                        )
                        FontPreference(
                            label = stringResource(R.string.ethornell_font_title),
                            value = font.substringAfterLast('/').ifBlank { stringResource(R.string.ethornell_font_default) },
                            followLabel = stringResource(R.string.ethornell_font_default),
                            onFollow = { if (!importingFont) font = "" },
                            onPick = { if (!importingFont) picker.launch("*/*") },
                            enabled = !importingFont,
                        )
                        Text(stringResource(R.string.ethornell_settings_note), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
                    }
                    }
                }
                item {
                    Box(Modifier.staggeredEntrance(1)) {
                        GlobalGraphicsSettings(graphics, GraphicsCapabilities.forSettings(family)) { graphics = it }
                    }
                }
            }
        }
    }
}
