package com.tyranor.next.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.ExternalEngineModule
import com.tyranor.next.core.engine.external.ExternalModuleAction
import com.tyranor.next.core.engine.external.ExternalModuleTarget
import com.tyranor.next.ui.common.NoRippleTextButton
import com.tyranor.next.ui.common.motion.BlurCrossfade
import com.tyranor.next.ui.common.motion.ExpandVisibility
import com.tyranor.next.ui.common.open
import com.tyranor.next.ui.common.rememberExternalModuleStatuses
import com.tyranor.next.ui.common.rememberSharedVectorPainter
import com.tyranor.next.ui.common.summary
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class ExternalHostState { Ready, UpdateAvailable, Unavailable }

/** 引擎设置共用状态行。过旧时保留获取入口，另有正式发布时也可查看发布页。 */
@Composable
internal fun ExternalHostStatusRow(module: ExternalEngineModule, description: String? = null) {
    val context = LocalContext.current
    val status = rememberExternalModuleStatuses(module) {
        listOf(ExternalModuleTarget(module))
    }[module.id]
    val state = when {
        status == null -> null
        !status.ready -> ExternalHostState.Unavailable
        status.update != null -> ExternalHostState.UpdateAvailable
        else -> ExternalHostState.Ready
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.engine_settings_impacto_module_status),
                style = MaterialTheme.typography.titleMedium,
            )
            BlurCrossfade(status.summary()) { summary ->
                Text(
                    summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        if (state != null) BlurCrossfade(state) { currentState ->
            val icon = when (currentState) {
                ExternalHostState.Ready -> Icons.Filled.CheckCircle
                ExternalHostState.UpdateAvailable -> Icons.AutoMirrored.Filled.Help
                ExternalHostState.Unavailable -> Icons.Filled.Cancel
            }
            val tint = when (currentState) {
                ExternalHostState.Ready -> MiuixTheme.colorScheme.primary
                ExternalHostState.UpdateAvailable -> MaterialTheme.colorScheme.tertiary
                ExternalHostState.Unavailable -> MaterialTheme.colorScheme.error
            }
            Icon(
                painter = rememberSharedVectorPainter(icon),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = tint,
            )
        }
    }
    ExpandVisibility(status?.canInstall == true) {
        NoRippleTextButton(
            text = stringResource(R.string.engine_settings_impacto_module_get),
            modifier = Modifier.padding(horizontal = 8.dp),
            onClick = { status?.target?.open(context, ExternalModuleAction.Install) },
        )
    }
    ExpandVisibility(status?.update != null) {
        NoRippleTextButton(
            text = stringResource(R.string.engine_module_download_latest),
            modifier = Modifier.padding(horizontal = 8.dp),
            onClick = { status?.target?.open(context, ExternalModuleAction.Update) },
        )
    }
}
