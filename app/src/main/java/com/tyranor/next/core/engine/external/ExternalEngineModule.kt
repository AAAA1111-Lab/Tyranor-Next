package com.tyranor.next.core.engine.external

import android.content.Intent
import android.content.Context
import androidx.annotation.StringRes
import com.tyranor.next.core.engine.EngineType
import java.util.Locale

/** 外置 APK 引擎模块的静态协议描述。 */
interface ExternalEngineModule {
    val id: String
    val engine: EngineType
    val displayName: String
    val packageName: String
    val action: String
    val defaultAlias: String
    val supportedAliases: Set<String>
    val distribution: ExternalEngineDistribution?
    val installUrl: String? get() = distribution?.installUrl
    val updateSource: ExternalEngineReleaseSource? get() = (distribution as? GitHubRelease)?.source

    /**
     * 可选：允许的安装包签名证书 SHA-256（小写十六进制）。非空时，安装状态与启动门禁在包名
     * 和版本之外还要求已安装 APK 的签名证书至少匹配其一；空集合保持仅按包名与版本判定的既有行为。
     */
    val publisherCertificateSha256: Set<String> get() = emptySet()

    /** Minimum installed APK versionCode accepted by this module; zero means any version. */
    val minimumVersionCode: Long get() = 0L

    /**
     * 启动某个目标（游戏记录里的 `launchTarget`）要求的最低 APK versionCode，默认就是模块级的 [minimumVersionCode]。
     * 个别目标依赖较新版本才有的能力时覆写（如 MAGES. 的 Windows／Steam 版 profile），
     * 让更老的版本只对这些目标提示更新，其余目标不受影响。
     */
    fun minimumVersionCodeFor(launchTarget: String): Long = minimumVersionCode

    /** 允许的 APK versionCode 上限；用于区分共用包名的不同引擎版本。 */
    val maximumVersionCode: Long get() = Long.MAX_VALUE

    @get:StringRes
    val displayNameRes: Int? get() = null

    /** 是否需要解析游戏目录真实路径。独立插件（仅拉起插件主界面）可覆写为 false。 */
    val requiresGameDirectoryPath: Boolean get() = true

    /**
     * 游戏记录指向单个入口文件而非目录（如 SWF）。
     * 启动时先由 [requiresGameDirectoryPath] 的目录解析改为解析入口文件所在目录；
     * 仅 Ruffle 等文件型外置模块覆写为 true，Ren'Py / RPG Maker 保持既有目录语义。
     */
    val launchEntryIsFile: Boolean get() = false

    @StringRes
    fun unsupportedSystemMessage(sdk: Int = android.os.Build.VERSION.SDK_INT): Int? = null

    val grantsLaunchUriPermissions: Boolean get() = true
    val acceptsGraphicsExtras: Boolean get() = true

    /** 是否支持通过显式 Intent 接收 `EXIT_TOKEN` 并在会话结束时广播退出回执。 */
    val supportsExitCallback: Boolean get() = false

    fun prepareForLaunch(context: Context, request: ExternalEngineLaunchRequest): ExternalEngineLaunchResult? = null

    fun buildLaunchIntent(context: Context, request: ExternalEngineLaunchRequest): Intent

    fun displayName(context: Context): String =
        displayNameRes?.let { context.getString(it) } ?: displayName

    fun supportsAlias(alias: String?): Boolean {
        val normalized = alias?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalized.isEmpty()) return false
        return normalized == packageName.lowercase(Locale.ROOT) ||
            normalized == defaultAlias.lowercase(Locale.ROOT) ||
            supportedAliases.any { it.equals(normalized, ignoreCase = true) }
    }
}
