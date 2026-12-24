package com.tyranor.next.ui.settings

import com.tyranor.next.ui.common.motion.PressSquishDefaults
import com.tyranor.next.ui.common.motion.pressSquish
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import androidx.compose.foundation.layout.Box
import android.widget.Toast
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.RuffleExternalEngineModule
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.theme.TopBarContentColor
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.TopBarIcon
import top.yukonga.miuix.kmp.basic.Scaffold
import com.tyranor.next.ui.common.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.tyranor.next.ui.common.notice.AppNotice

/** Ruffle 外置模块全局设置：模块安装状态 + SWF 渲染参数，由顶部保存按钮统一落盘。 */
@Composable
internal fun RuffleSettingsScreen() {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(EngineSettingsStore.loadRuffle(context)) }

    MiuixSettingsTheme {
        Scaffold(
            modifier = Modifier.skipEntranceOnDrag(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                AppSecondaryTopBar(
                    title = stringResource(R.string.engine_settings_ruffle_title),
                    background = Color.Transparent,
                    contentColor = TopBarContentColor,
                    trailing = {
                        TopBarIcon(
                            painterResource(R.drawable.ic_save),
                            stringResource(R.string.engine_settings_save_content_description),
                            MiuixTheme.colorScheme.primary,
                        ) {
                            EngineSettingsStore.saveRuffle(context, settings)
                            AppNotice.makeText(context, R.string.engine_settings_saved, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().navigationBarsPadding()
                    .padding(top = padding.calculateTopPadding()),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    // 设置卡片随页面入场弹入（与其他引擎设置页的卡片同一节奏）
                    Box(Modifier.staggeredEntrance(0)) {
                    EngineCard(stringResource(R.string.engine_settings_ruffle_card)) {
                        ExternalHostStatusRow(RuffleExternalEngineModule)
                        DropdownRow(
                            stringResource(R.string.engine_settings_ruffle_backend),
                            ruffleBackendOptions(),
                            settings.backend,
                        ) { settings = settings.copy(backend = it) }
                        DropdownRow(
                            stringResource(R.string.engine_settings_ruffle_quality),
                            ruffleQualityOptions(),
                            settings.quality,
                        ) { settings = settings.copy(quality = it) }
                        DropdownRow(
                            stringResource(R.string.engine_settings_ruffle_scale_mode),
                            ruffleScaleModeOptions(),
                            settings.scaleMode,
                        ) { settings = settings.copy(scaleMode = it) }
                        SwitchPreference(
                            modifier = Modifier.pressSquish(scale = PressSquishDefaults.RowScale),
                            title = stringResource(R.string.engine_settings_ruffle_letterbox),
                            checked = EngineSettingsStore.normalizeRuffleLetterbox(settings.letterbox) ==
                                EngineSettingsStore.RUFFLE_LETTERBOX_ON,
                            onCheckedChange = { enabled ->
                                settings = settings.copy(
                                    letterbox = if (enabled) {
                                        EngineSettingsStore.RUFFLE_LETTERBOX_ON
                                    } else {
                                        "off"
                                    },
                                )
                            },
                        )
                        DropdownRow(
                            stringResource(R.string.engine_settings_ruffle_load_behavior),
                            ruffleLoadBehaviorOptions(),
                            settings.loadBehavior,
                        ) { settings = settings.copy(loadBehavior = it) }
                        DropdownRow(
                            stringResource(R.string.engine_settings_ruffle_screen_timeout),
                            ruffleScreenTimeoutOptions(),
                            settings.screenTimeout.toString(),
                        ) {
                            settings = settings.copy(
                                screenTimeout = EngineSettingsStore.normalizeRuffleScreenTimeout(it.toIntOrNull()),
                            )
                        }
                        Text(
                            stringResource(R.string.engine_settings_ruffle_note),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }
                    }
                }
            }
        }
    }
}
