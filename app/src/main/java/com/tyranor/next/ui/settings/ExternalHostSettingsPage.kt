package com.tyranor.next.ui.settings

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.ExternalEngineModule
import com.tyranor.next.core.settings.ExternalHostLanguage
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.TopBarContentColor
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.TopBarIcon
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import com.tyranor.next.ui.common.notice.AppNotice
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ExternalHostSettingsPage(
    module: ExternalEngineModule,
    @StringRes title: Int,
    @StringRes cardTitle: Int,
    @StringRes hint: Int,
    onSave: () -> Unit,
    rows: @Composable () -> Unit,
) {
    val context = LocalContext.current

    MiuixSettingsTheme {
        Scaffold(
            modifier = Modifier.skipEntranceOnDrag(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                AppSecondaryTopBar(
                    title = stringResource(title),
                    background = Color.Transparent,
                    contentColor = TopBarContentColor,
                    trailing = {
                        TopBarIcon(
                            painterResource(R.drawable.ic_save),
                            stringResource(R.string.engine_settings_save_content_description),
                            MiuixTheme.colorScheme.primary,
                        ) {
                            onSave()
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
                        EngineCard(stringResource(cardTitle)) {
                            ExternalHostStatusRow(module)
                        }
                    }
                }
                item {
                    Box(Modifier.staggeredEntrance(1)) {
                        EngineCard(stringResource(R.string.engine_settings_host_runtime)) {
                            rows()
                            Text(
                                stringResource(hint),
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

@Composable
internal fun HostPercentChoice(
    @StringRes label: Int,
    value: Int?,
    globalValue: Int?,
    isOverride: Boolean,
    followGame: String,
    onSet: (Int?) -> Unit,
) {
    val options = remember { (0..100 step 10).map { it.toString() to "$it%" } }
    HostSettingChoice(
        label, options, value?.toString(), globalValue?.toString().orEmpty(), isOverride, followGame,
    ) { onSet(it?.toIntOrNull()) }
}

@Composable
internal fun HostLanguageChoice(
    language: String?,
    globalLanguage: String?,
    isOverride: Boolean,
    followGame: String,
    onChange: (String?) -> Unit,
) {
    HostSettingChoice(
        R.string.external_host_language,
        listOf(
            ExternalHostLanguage.AUTO to stringResource(R.string.external_host_language_auto),
            ExternalHostLanguage.JA to stringResource(R.string.external_host_language_ja),
            ExternalHostLanguage.ZH_CN to stringResource(R.string.external_host_language_zh),
        ),
        language,
        globalLanguage ?: ExternalHostLanguage.AUTO,
        isOverride,
        followGame,
        onChange,
    )
}

/**
 * 三态下拉行。[value] 为 null 时：单游戏模式表示跟随全局，全局模式停在「跟随游戏内设置」
 * （语言没有该项，停在首项「自动」）。
 */
@Composable
private fun HostSettingChoice(
    @StringRes label: Int,
    options: List<Pair<String, String>>,
    value: String?,
    globalValue: String,
    isOverride: Boolean,
    followGameLabel: String,
    onChange: (String?) -> Unit,
) {
    val title = stringResource(label)
    if (isOverride) {
        OverrideChoice(title, options.toMap(), globalValue, value, emptyLabel = followGameLabel, onSet = onChange)
    } else {
        val withFollow = if (options.first().first == ExternalHostLanguage.AUTO) {
            options
        } else {
            listOf("" to followGameLabel) + options
        }
        DropdownRow(title, withFollow, value.orEmpty()) { onChange(it.ifEmpty { null }) }
    }
}
