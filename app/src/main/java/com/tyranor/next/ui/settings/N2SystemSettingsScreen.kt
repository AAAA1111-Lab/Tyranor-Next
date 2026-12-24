package com.tyranor.next.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.N2SystemExternalEngineModule
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.N2SystemSettings
import com.tyranor.next.ui.common.SwitchPreference

@Composable
internal fun N2SystemSettingsScreen() {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(EngineSettingsStore.loadN2System(context)) }
    ExternalHostSettingsPage(
        module = N2SystemExternalEngineModule,
        title = R.string.engine_settings_n2system_title,
        cardTitle = R.string.engine_settings_n2system_card,
        hint = R.string.engine_settings_n2system_module_description,
        onSave = { EngineSettingsStore.saveN2System(context, settings) },
    ) {
        N2SystemSettingsRows(settings) { settings = it }
    }
}

/** 全局页与单游戏页共用；[global] 非空表示单游戏覆盖模式。 */
@Composable
internal fun N2SystemSettingsRows(
    settings: N2SystemSettings,
    global: N2SystemSettings? = null,
    onChange: (N2SystemSettings) -> Unit,
) {
    val stretch = stringResource(R.string.engine_settings_fullscreen_stretch)
    val swap = stringResource(R.string.engine_settings_n2system_swap)
    val fps = stringResource(R.string.engine_settings_yuris_fps)
    val limits = N2SystemSettings.FPS.map { it.toString() to stringResource(R.string.engine_settings_yuris_fps_value, it) }
    val backend = stringResource(R.string.engine_settings_ruffle_backend)
    val backends = listOf(
        N2SystemSettings.AUTO to stringResource(R.string.engine_settings_ruffle_backend_auto),
        N2SystemSettings.GLES to stringResource(R.string.engine_settings_n2system_gles),
    )
    if (global == null) {
        SwitchPreference(title = stretch, checked = settings.stretch == true, onCheckedChange = { onChange(settings.copy(stretch = it)) })
        DropdownRow(fps, limits, settings.fpsLimit.toString()) { onChange(settings.copy(fpsLimit = it.toInt())) }
        SwitchPreference(title = swap, checked = settings.swapConfirmCancel == true, onCheckedChange = { onChange(settings.copy(swapConfirmCancel = it)) })
        DropdownRow(backend, backends, settings.renderBackend.orEmpty()) { onChange(settings.copy(renderBackend = it)) }
    } else {
        OverrideSwitch(stretch, global.stretch == true, settings.stretch) { onChange(settings.copy(stretch = it)) }
        OverrideChoice(fps, limits.toMap(), global.fpsLimit.toString(), settings.fpsLimit?.toString()) {
            onChange(settings.copy(fpsLimit = it?.toIntOrNull()))
        }
        OverrideSwitch(swap, global.swapConfirmCancel == true, settings.swapConfirmCancel) {
            onChange(settings.copy(swapConfirmCancel = it))
        }
        OverrideChoice(backend, backends.toMap(), global.renderBackend.orEmpty(), settings.renderBackend) {
            onChange(settings.copy(renderBackend = it))
        }
    }
}
