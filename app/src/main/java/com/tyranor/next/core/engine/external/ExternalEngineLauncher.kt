package com.tyranor.next.core.engine.external

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.util.Log
import com.tyranor.next.core.engine.graphics.GraphicsLaunchPolicy
import com.tyranor.next.core.engine.graphics.putGraphicsExtras
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.util.Locale

/** 外置 APK 引擎启动与安装状态检查。 */
object ExternalEngineLauncher {
    private const val TAG = "ExternalEngineLaunch"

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

        /** 准备与取消检查完成，[request] 已按判定结果携带具体单向横屏方向。 */
        internal class Ready(val request: ExternalEngineLaunchRequest) : PreparedLaunchRequest()
    }

    internal data class InstalledPackage(
        val code: Long,
        val versionName: String?,
        val signerCertificateSha256: Set<String> = emptySet(),
    )

    internal fun readPackage(context: Context, packageName: String): InstalledPackage? {
        val manager = context.applicationContext.packageManager
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(signingQueryFlags().toLong()))
            } else {
                @Suppress("DEPRECATION")
                manager.getPackageInfo(packageName, signingQueryFlags())
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            InstalledPackage(code, info.versionName, readSignerCertificateSha256(info))
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun signingQueryFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    private fun readSignerCertificateSha256(info: PackageInfo): Set<String> {
        val signatures: Array<Signature>? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.let { signingInfo ->
                    if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
                }
            } else {
                @Suppress("DEPRECATION")
                info.signatures
            }
        }.getOrNull()
        return signatures.orEmpty().mapNotNull { signature ->
            runCatching {
                MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                    .joinToString("") { byte -> "%02x".format(Locale.ROOT, byte.toInt() and 0xFF) }
            }.getOrNull()
        }.toSet()
    }

    /** 启动前即时读包，页面刷新则复用同一轮的包信息。 */
    fun checkInstallation(
        context: Context,
        module: ExternalEngineModule,
        launchTarget: String? = null,
    ): ExternalEngineLaunchResult? = checkInstallation(ExternalModuleTarget(module, launchTarget)) {
        readPackage(context, it)
    }

    internal fun checkInstallation(
        target: ExternalModuleTarget,
        lookup: (String) -> InstalledPackage?,
    ): ExternalEngineLaunchResult? {
        val module = target.module
        module.unsupportedSystemMessage()?.let {
            return ExternalEngineLaunchResult.failure(ExternalEngineErrorCode.PREPARE_FAILED, messageRes = it)
        }
        val installed = lookup(module.packageName)
        val error = when {
            installed == null -> ExternalEngineErrorCode.PACKAGE_NOT_INSTALLED
            !publisherMatches(module, installed) -> ExternalEngineErrorCode.PACKAGE_PUBLISHER_MISMATCH
            else -> versionCodeError(installed.code, module, target.launchTarget) ?: return null
        }
        return ExternalEngineLaunchResult.failure(
            error,
            moduleNameRes = module.displayNameRes,
            moduleNameFallback = module.displayName,
            engineName = module.engine.displayName,
            installTarget = target.takeIf { module.installUrl != null },
        )
    }

    /** 发布者校验独立于版本检查：声明了签名证书的模块拒绝同包名的非官方宿主。 */
    internal fun publisherMatches(module: ExternalEngineModule, installed: InstalledPackage): Boolean {
        val expected = module.publisherCertificateSha256
        if (expected.isEmpty()) return true
        return installed.signerCertificateSha256.any { digest -> expected.any { it.equals(digest, ignoreCase = true) } }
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
     * @param orientationResolver 可选启动朝向解析回调；在 [ExternalEngineModule.prepareForLaunch]
     *   成功完成后、`startActivity` 之前执行，异常（除 [CancellationException]）回落 [request] 原方向。
     * @param cancellationCheck 可重入取消检查点（生产为 `launchContext.ensureActive()`），在准备、方向解析、
     *   Intent 构造后检查。部分模块构造 Intent 时需要读取游戏目录或宿主资源。
     */
    fun launch(
        context: Context,
        module: ExternalEngineModule,
        request: ExternalEngineLaunchRequest,
        orientationResolver: (() -> Int)? = null,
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
            orientationResolver = orientationResolver,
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
                installTarget = ExternalModuleTarget(module, request.launchTarget).takeIf { module.installUrl != null },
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
     * 执行 [prepareStep] 并在启动前完成方向解析的编排（internal 以便测试直接驱动，生产走 [launch]）。
     *
     * 执行顺序：[prepareStep]（失败即 [PreparedLaunchRequest.Failed]，不触发取消检查与方向解析）
     * → [cancellationCheck]（取消检查点 ①，准备完成后快速失败）→ 方向解析（[orientationResolver]
     * 非 null 时执行并归一化，解析异常回落 request 原方向并经 [onOrientationResolveFailed] 上报）
     * → [cancellationCheck]（取消检查点 ②，闭合解析窗口）→ [PreparedLaunchRequest.Ready]。
     *
     * [cancellationCheck] 是**取消检查点**而非「startActivity 前钩子」：它会被调用两次，
     * 传入的实现必须可重入（生产为 `launchContext.ensureActive()`）。
     */
    internal fun prepareRequest(
        prepareStep: () -> ExternalEngineLaunchResult?,
        request: ExternalEngineLaunchRequest,
        orientationResolver: (() -> Int)? = null,
        cancellationCheck: (() -> Unit)? = null,
        onOrientationResolveFailed: (Throwable) -> Unit = {
            Log.w(TAG, "orientation resolver failed, fall back to request orientation", it)
        },
    ): PreparedLaunchRequest {
        prepareStep()?.let { return PreparedLaunchRequest.Failed(it) }
        // 外置模块准备（如 RPG Maker 创建 RTP 环境、写 configuration.json）完成后再检查取消
        // 并解析此刻握持方向，避免准备耗时期间设备旋转导致沿用过期方向。
        cancellationCheck?.invoke()
        val resolvedRequest = if (orientationResolver != null) {
            request.copy(
                orientation = resolveOrientationSafely(
                    orientationResolver,
                    request,
                    onOrientationResolveFailed,
                ),
            )
        } else {
            request
        }
        cancellationCheck?.invoke()
        return PreparedLaunchRequest.Ready(resolvedRequest)
    }

    /**
     * 方向解析容错（ROB-08）：解析器抛出的取消异常原样传播（取消不是失败，类型化失败路径
     * 不吞取消）；其余 [RuntimeException] 记日志后回落请求原方向——解析失败不应让整个启动
     * 失败，模块宿主拿到请求原方向仍可正常运行。
     */
    private fun resolveOrientationSafely(
        orientationResolver: () -> Int,
        request: ExternalEngineLaunchRequest,
        onFailed: (Throwable) -> Unit,
    ): Int =
        try {
            ExternalEngineContract.normalizeOrientation(orientationResolver())
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: RuntimeException) {
            onFailed(failure)
            request.orientation
        }

    /** 构造系统卸载 Intent；只接受注册表中的模块对象。 */
    internal fun buildUninstallIntent(module: ExternalEngineModule): Intent {
        require(module in ExternalEngineModuleRegistry.modules) { "Unregistered external engine module: ${module.id}" }
        return Intent(Intent.ACTION_DELETE, Uri.fromParts("package", module.packageName, null))
            .putExtra(Intent.EXTRA_RETURN_RESULT, true)
    }

    fun openInstallPage(context: Context, target: ExternalModuleTarget, action: ExternalModuleAction): Boolean =
        target.url(action)?.let { openInstallPage(context, it) } == true

    fun openInstallPage(context: Context, emulator: EmulatorTarget): Boolean =
        openInstallPage(context, emulator.installUrl)

    private fun openInstallPage(context: Context, url: String): Boolean {
        if (!url.startsWith("https://")) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.applicationContext.startActivity(intent)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            false
        }
    }
}
