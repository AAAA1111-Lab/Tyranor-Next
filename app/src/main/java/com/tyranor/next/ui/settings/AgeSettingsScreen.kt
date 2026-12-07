package com.tyranor.next.ui.settings

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.AgeExternalEngineModule
import com.tyranor.next.core.engine.external.ExternalEngineLauncher
import com.tyranor.next.core.settings.AgeSettings
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.PageTextColor
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.ArrowPreference
import com.tyranor.next.ui.common.SwitchPreference
import com.tyranor.next.ui.common.TopBarIcon
import com.tyranor.next.ui.common.motion.PressSquishDefaults
import com.tyranor.next.ui.common.motion.pressSquish
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import com.tyranor.next.ui.common.notice.AppNotice
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AgeSettingsScreen() {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(EngineSettingsStore.loadAge(context)) }
    var moduleReady by remember {
        mutableStateOf(ExternalEngineLauncher.checkInstallation(context, AgeExternalEngineModule) == null)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        moduleReady = ExternalEngineLauncher.checkInstallation(context, AgeExternalEngineModule) == null
    }

    MiuixSettingsTheme {
        Scaffold(
            modifier = Modifier.skipEntranceOnDrag(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                AppSecondaryTopBar(
                    title = stringResource(R.string.engine_settings_age_title),
                    background = Color.Transparent,
                    contentColor = PageTextColor,
                    trailing = {
                        TopBarIcon(
                            painterResource(R.drawable.ic_save),
                            stringResource(R.string.engine_settings_save_content_description),
                            MiuixTheme.colorScheme.primary,
                        ) {
                            EngineSettingsStore.saveAge(context, settings)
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
                        EngineCard(stringResource(R.string.external_age_module_name)) {
                            ArrowPreference(
                                title = stringResource(
                                    if (moduleReady) R.string.engine_module_installed else R.string.engine_module_install_or_update,
                                ),
                                showArrow = !moduleReady,
                                enabled = !moduleReady,
                                onClick = {
                                    if (!ExternalEngineLauncher.openInstallPage(context, AgeExternalEngineModule)) {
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
                item {
                    Box(Modifier.staggeredEntrance(1)) {
                        EngineCard(stringResource(R.string.engine_settings_age_runtime)) {
                            AgeSettingsRows(settings) { settings = it }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AgeSettingsRows(
    settings: AgeSettings,
    global: AgeSettings? = null,
    onChange: (AgeSettings) -> Unit,
) {
    val base = (global ?: AgeSettings.Defaults).withFallback(AgeSettings.Defaults)
    val isOverride = global != null

    AgeChoice(
        R.string.engine_settings_renderer,
        AgeSettings.RENDER_BACKENDS.zip(
            listOf(
                "OpenGL ES 3",
                stringResource(R.string.engine_settings_age_renderer_software),
            ),
        ),
        settings.renderBackend,
        requireNotNull(base.renderBackend),
        isOverride,
    ) { onChange(settings.copy(renderBackend = it)) }

    AgeChoice(
        R.string.engine_settings_age_chinese_text,
        AgeSettings.CHINESE_TEXT_MODES.zip(
            listOf(
                stringResource(R.string.engine_settings_age_chinese_auto),
                stringResource(R.string.engine_settings_age_chinese_on),
                stringResource(R.string.engine_settings_age_chinese_off),
            ),
        ),
        settings.chineseText,
        requireNotNull(base.chineseText),
        isOverride,
    ) { onChange(settings.copy(chineseText = it)) }

    AgeChoice(
        R.string.engine_settings_age_language,
        AgeSettings.LANGUAGES.zip(
            listOf(
                stringResource(R.string.engine_settings_age_follow_app),
                stringResource(R.string.engine_settings_age_lang_zh_hans),
                stringResource(R.string.engine_settings_age_lang_zh_hant),
                stringResource(R.string.settings_language_ja),
                stringResource(R.string.settings_language_en),
            ),
        ),
        settings.language,
        requireNotNull(base.language),
        isOverride,
    ) { onChange(settings.copy(language = it)) }

    AgeSwitch(
        R.string.engine_settings_age_no_mods,
        settings.noMods,
        base.noMods == true,
        isOverride,
    ) { onChange(settings.copy(noMods = it)) }

    AgeSwitch(
        R.string.engine_settings_age_allow_bmp_as_agf,
        settings.allowBmpAsAgf,
        base.allowBmpAsAgf == true,
        isOverride,
    ) { onChange(settings.copy(allowBmpAsAgf = it)) }

    AgeSwitch(
        R.string.engine_settings_age_touch_controls,
        settings.touchControls,
        base.touchControls == true,
        isOverride,
    ) { onChange(settings.copy(touchControls = it)) }
}

@Composable
private fun AgeChoice(
    @StringRes label: Int,
    options: List<Pair<String, String>>,
    value: String?,
    base: String,
    isOverride: Boolean,
    onChange: (String?) -> Unit,
) {
    val title = stringResource(label)
    if (isOverride) {
        val optionMap = options.toMap()
        OverrideChoice(title, optionMap, base, value, emptyLabel = optionMap[""].orEmpty(), onSet = onChange)
    } else {
        DropdownRow(title, options, value ?: base, onChange)
    }
}

@Composable
private fun AgeSwitch(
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
