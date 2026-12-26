package com.tyranor.next.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.ExternalEngineErrorCode
import com.tyranor.next.core.engine.external.ExternalEngineLauncher
import com.tyranor.next.core.engine.external.ExternalEngineModule
import com.tyranor.next.core.engine.external.ExternalModuleAction
import com.tyranor.next.core.engine.external.ExternalModuleStatus
import com.tyranor.next.core.engine.external.ExternalModuleTarget
import com.tyranor.next.core.engine.external.externalModuleStatuses
import com.tyranor.next.ui.common.notice.AppNotice
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** 每次返回重新确定目标并查包。更换游戏或页面离开前台时，旧轮次停止发布。 */
@Composable
internal fun rememberExternalModuleStatuses(
    key: Any,
    enabled: Boolean = true,
    targets: suspend () -> List<ExternalModuleTarget>,
): Map<String, ExternalModuleStatus> {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var statuses by remember(key) { mutableStateOf(emptyMap<String, ExternalModuleStatus>()) }
    if (enabled) LifecycleResumeEffect(key) {
        // 上一轮可能还在阻塞式 HTTP 读取中，恢复前台查包无需等待旧请求退出。
        val job = scope.launch {
            externalModuleStatuses(app, targets()).collect {
                ensureActive()
                statuses = it
            }
        }
        onPauseOrDispose { job.cancel() }
    }
    return statuses
}

@get:StringRes
internal val ExternalModuleStatus?.summaryRes: Int
    get() = when {
        this == null -> R.string.common_loading
        failure?.messageRes != null -> failure.messageRes
        failure?.error == ExternalEngineErrorCode.PACKAGE_NOT_INSTALLED -> R.string.engine_module_not_installed
        failure?.error == ExternalEngineErrorCode.PACKAGE_VERSION_MISMATCH -> R.string.engine_module_mismatch
        failure?.error == ExternalEngineErrorCode.PACKAGE_PUBLISHER_MISMATCH -> R.string.engine_module_publisher_mismatch
        !ready -> R.string.engine_module_outdated
        update != null -> R.string.engine_module_update_available
        else -> R.string.engine_module_installed
    }

@Composable
internal fun ExternalModuleStatus?.summary(): String {
    val update = this?.update
    if (this == null || update == null) return stringResource(summaryRes)
    val versions = stringResource(R.string.engine_module_update_versions, update.installedVersion, update.latestVersion)
    return if (ready) versions else stringResource(summaryRes) + "\n" + versions
}

internal fun ExternalModuleTarget.open(context: Context, action: ExternalModuleAction): Boolean {
    val opened = ExternalEngineLauncher.openInstallPage(context, this, action)
    if (!opened) {
        AppNotice.makeText(context, R.string.engine_open_download_failed, Toast.LENGTH_SHORT, AppNotice.Kind.Failure).show()
    }
    return opened
}

/** 拉起系统卸载界面；卸载完成后由返回前台的 RESUME 重查刷新状态。 */
@Composable
internal fun rememberExternalModuleUninstaller(): (ExternalEngineModule) -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    return remember(context, launcher) {
        { module ->
            val launched = try {
                launcher.launch(ExternalEngineLauncher.buildUninstallIntent(module))
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (!launched) {
                AppNotice.makeText(
                    context,
                    R.string.engine_module_management_uninstall_failed,
                    Toast.LENGTH_SHORT,
                    AppNotice.Kind.Failure,
                ).show()
            }
        }
    }
}
