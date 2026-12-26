package com.tyranor.next.core.engine.external

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** 可启动性由本机与目标决定，远端更新永远不覆盖本地失败原因。 */
internal data class ExternalModuleStatus(
    val target: ExternalModuleTarget,
    val failure: ExternalEngineLaunchResult?,
    val installed: ExternalEngineLauncher.InstalledPackage? = null,
    val canUninstall: Boolean = false,
    val update: ExternalEngineUpdate? = null,
) {
    val ready: Boolean get() = failure == null
    val canInstall: Boolean get() = failure?.installTarget != null
}

internal fun externalModuleStatuses(
    context: Context,
    targets: List<ExternalModuleTarget>,
): Flow<Map<String, ExternalModuleStatus>> = externalModuleStatuses(
    targets,
    lookup = { ExternalEngineLauncher.readPackage(context, it) },
    check = ExternalEngineUpdateChecker::check,
).flowOn(Dispatchers.IO)

/** 一轮只读一次同包信息（包括缺包）。先发布本地结果，再逐项交付更新，取消时一起停止。 */
internal fun externalModuleStatuses(
    targets: List<ExternalModuleTarget>,
    lookup: (String) -> ExternalEngineLauncher.InstalledPackage?,
    check: suspend (ExternalEngineReleaseSource, String) -> ExternalEngineUpdate?,
): Flow<Map<String, ExternalModuleStatus>> = flow {
    val packages = mutableMapOf<String, ExternalEngineLauncher.InstalledPackage?>()
    for (name in targets.map { it.module.packageName }.distinct()) {
        if (name !in packages) packages[name] = lookup(name)
    }
    val local = targets.associate { target ->
        val module = target.module
        val failure = ExternalEngineLauncher.checkInstallation(target) { name ->
            if (name !in packages) packages[name] = lookup(name)
            packages[name]
        }
        val installed = packages[module.packageName]
        val canUninstall = module.unsupportedSystemMessage() == null &&
            installed != null &&
            (module.packageName !in sharedModulePackages ||
                ExternalEngineLauncher.versionCodeError(installed.code, module, target.launchTarget) == null)
        module.id to ExternalModuleStatus(
            target = target,
            failure = failure,
            installed = installed,
            canUninstall = canUninstall,
        )
    }
    emit(local)
    var latest = local
    channelFlow {
        for (status in local.values) {
            val module = status.target.module
            val source = module.updateSource ?: continue
            val version = packages[module.packageName]?.versionName ?: continue
            if (status.failure?.error == ExternalEngineErrorCode.PREPARE_FAILED) continue
            launch {
                val update = check(source, version) ?: return@launch
                send(module.id to status.copy(update = update))
            }
        }
    }.collect { entry ->
        latest = latest + entry
        emit(latest)
    }
}

/** 全量注册表中同包对应多个不同模块 id 的包名集合（如共用包名的 Ren'Py 变体）。 */
private val sharedModulePackages: Set<String> = ExternalEngineModuleRegistry.modules
    .groupBy { it.packageName }
    .filterValues { modules -> modules.map { it.id }.distinct().size > 1 }
    .keys
