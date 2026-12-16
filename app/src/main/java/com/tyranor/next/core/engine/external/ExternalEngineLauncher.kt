package com.tyranor.next.core.engine.external

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.tyranor.next.core.engine.graphics.GraphicsLaunchPolicy
import com.tyranor.next.core.engine.graphics.putGraphicsExtras

/** 外置 APK 引擎启动与安装状态检查。 */
object ExternalEngineLauncher {
    internal fun dispatchIntent(
        context: Context,
        module: ExternalEngineModule,
        request: ExternalEngineLaunchRequest,
    ): Intent = module.buildLaunchIntent(context, request).apply {
        addFlags(dispatchFlags(module))
        putGraphicsExtras(dispatchGraphics(module, extras?.keySet().orEmpty()))
    }

    internal fun dispatchFlags(module: ExternalEngineModule): Int =
        Intent.FLAG_ACTIVITY_NEW_TASK or if (module.grantsLaunchUriPermissions) {
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        } else 0

    internal fun dispatchGraphics(module: ExternalEngineModule, keys: Set<String>): Map<String, Any> =
        if (module.acceptsGraphicsExtras) GraphicsLaunchPolicy.missingDisabledExtras(keys) else emptyMap()

    /** [prepareRequest] 的类型化结果：失败与就绪二选一，消除「请求与失败双可空」的歧义。 */
    internal sealed class PreparedLaunchRequest {
        /** prepareStep 判定不可启动；启动链应立即返回该类型化失败，不再组装 Intent。 */
        internal class Failed(val failure: ExternalEngineLaunchResult) : PreparedLaunchRequest()

        /** 准备与取消检查完成，可继续组装并派发启动 Intent。 */
        internal class Ready(val request: ExternalEngineLaunchRequest) : PreparedLaunchRequest()
    }

    fun isPackageInstalled(context: Context, module: ExternalEngineModule): Boolean =
        checkInstallation(context, module) == null

    internal fun packageInfo(context: Context, module: ExternalEngineModule): PackageInfo {
        val packageManager = context.applicationContext.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(module.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(module.packageName, 0)
        }
    }

    /**
     * 模块缺失或版本不匹配时返回类型化失败，可用时返回 null。
     * 传入 [launchTarget] 时按该目标要求的最低版本（[ExternalEngineModule.minimumVersionCodeFor]）判定，
     * 不传则只看模块级要求（引擎页、设置页的安装状态）。
     */
    fun checkInstallation(
        context: Context,
        module: ExternalEngineModule,
        launchTarget: String? = null,
    ): ExternalEngineLaunchResult? {
        module.unsupportedSystemMessage()?.let {
            return ExternalEngineLaunchResult.failure(ExternalEngineErrorCode.PREPARE_FAILED, messageRes = it)
        }
        return try {
            val packageInfo = packageInfo(context, module)
            val installedVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
            val versionError = versionCodeError(installedVersionCode, module, launchTarget)
            if (versionError != null) {
                ExternalEngineLaunchResult.failure(
                    versionError,
                    moduleNameRes = module.displayNameRes,
                    moduleNameFallback = module.displayName,
                    engineName = module.engine.displayName,
                    installUrl = module.installUrl,
                )
            } else {
                null
            }
        } catch (_: PackageManager.NameNotFoundException) {
            ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.PACKAGE_NOT_INSTALLED,
                moduleNameRes = module.displayNameRes,
                moduleNameFallback = module.displayName,
                engineName = module.engine.displayName,
                installUrl = module.installUrl,
            )
        }
    }

    internal fun isVersionCodeSupported(installed: Long, minimum: Long): Boolean =
        minimum <= 0L || installed >= minimum

    internal fun versionCodeError(
        installed: Long,
        module: ExternalEngineModule,
        launchTarget: String? = null,
    ): ExternalEngineErrorCode? {
        val minimum = launchTarget?.let(module::minimumVersionCodeFor) ?: module.minimumVersionCode
        return when {
            !isVersionCodeSupported(installed, minimum) -> ExternalEngineErrorCode.PACKAGE_OUTDATED
            installed > module.maximumVersionCode -> ExternalEngineErrorCode.PACKAGE_VERSION_MISMATCH
            else -> null
        }
    }

    /**
     * 拉起外置 APK 引擎宿主。
     *
     * @param cancellationCheck 可重入取消检查点（生产为 `launchContext.ensureActive()`），在准备与
     *   Intent 构造后检查。部分模块构造 Intent 时需要读取游戏目录或宿主资源。
     */
    fun launch(
        context: Context,
        module: ExternalEngineModule,
        request: ExternalEngineLaunchRequest,
        cancellationCheck: (() -> Unit)? = null,
    ): ExternalEngineLaunchResult {
        if (module.requiresGameDirectoryPath && request.gameDirectoryPath.isBlank()) {
            return ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                engineName = request.game.engine.displayName,
            )
        }
        checkInstallation(context, module, request.launchTarget)?.let { return it }
        val prepared = prepareRequest(
            prepareStep = { module.prepareForLaunch(context, request) },
            request = request,
            cancellationCheck = cancellationCheck,
        )
        val resolvedRequest = when (prepared) {
            is PreparedLaunchRequest.Failed -> return prepared.failure
            is PreparedLaunchRequest.Ready -> prepared.request
        }

        val intent = dispatchIntent(context, module, resolvedRequest)
        cancellationCheck?.invoke()
        return try {
            context.applicationContext.startActivity(intent)
            ExternalEngineLaunchResult.success()
        } catch (_: ActivityNotFoundException) {
            ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.ACTIVITY_NOT_FOUND,
                moduleNameRes = module.displayNameRes,
                moduleNameFallback = module.displayName,
                installUrl = module.installUrl,
            )
        } catch (_: SecurityException) {
            ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.SECURITY_EXCEPTION,
                moduleNameRes = module.displayNameRes,
                moduleNameFallback = module.displayName,
            )
        } catch (t: Throwable) {
            ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.LAUNCH_EXCEPTION,
                moduleNameRes = module.displayNameRes,
                moduleNameFallback = module.displayName,
                detail = t.message,
            )
        }
    }

    /**
     * 执行 [prepareStep] 与准备后取消检查的编排（internal 以便测试直接驱动，生产走 [launch]）。
     *
     * 执行顺序：[prepareStep]（失败即 [PreparedLaunchRequest.Failed]，不触发取消检查）
     * → [cancellationCheck]（准备完成后快速失败）→ [PreparedLaunchRequest.Ready]。
     */
    internal fun prepareRequest(
        prepareStep: () -> ExternalEngineLaunchResult?,
        request: ExternalEngineLaunchRequest,
        cancellationCheck: (() -> Unit)? = null,
    ): PreparedLaunchRequest {
        prepareStep()?.let { return PreparedLaunchRequest.Failed(it) }
        // 外置模块准备（如 RPG Maker 创建 RTP 环境、写 configuration.json）完成后检查取消。
        cancellationCheck?.invoke()
        return PreparedLaunchRequest.Ready(request)
    }

    fun openInstallPage(context: Context, module: ExternalEngineModule): Boolean =
        module.unsupportedSystemMessage() == null && module.installUrl?.let { openInstallPage(context, it) } == true

    fun openInstallPage(context: Context, url: String): Boolean {
        if (url.isBlank()) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.applicationContext.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
