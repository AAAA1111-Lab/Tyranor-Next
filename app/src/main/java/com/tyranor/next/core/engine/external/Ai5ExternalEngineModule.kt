package com.tyranor.next.core.engine.external

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.scan.Ai5WinGameCatalog
import com.tyranor.next.core.game.scan.EngineScanner
import java.io.File
import java.util.Locale

/**
 * AI5WIN（elf AI5 引擎）外置 APK 引擎模块。
 *
 * 运行库为独立 SDL2 宿主 APK（`SIRENA-Core/Tyranor-Next-AI5WIN`，上游 `nunuhara/ai5-sdl2`），
 * 与内置宿主相互独立；启动协议集中在本文件和 [Ai5HostContract] 内。
 */
object Ai5ExternalEngineModule : ExternalEngineModule {
    override val id: String = Ai5HostContract.ENGINE_ID
    override val engine: EngineType = EngineType.AI5WIN
    override val displayName: String = engine.displayName
    override val displayNameRes: Int = R.string.external_ai5win_module_name
    override val packageName: String = Ai5HostContract.PACKAGE
    override val action: String = Ai5HostContract.ACTION_LAUNCH
    override val defaultAlias: String = EngineScanner.AI5WIN_MODULE_ALIAS
    override val supportedAliases: Set<String> = setOf("external.ai5win", "external.ai5")

    override val distribution = GitHubRelease(
        source = ExternalEngineReleaseSource("SIRENA-Core/Tyranor-Next-AI5WIN", "v"),
        assetName = "Tyranor-Next-AI5WIN.apk",
    )

    /** v0.1.2（versionCode 3）起宿主固定使用资产名并提供共享存储授权引导。 */
    override val minimumVersionCode: Long = Ai5HostContract.MINIMUM_VERSION_CODE

    /** 只接受官方发布签名证书签名的同包名 APK，拒绝占用包名的非官方宿主。 */
    override val publisherCertificateSha256: Set<String> = Ai5HostContract.PUBLISHER_CERT_SHA256
    override val requiresGameDirectoryPath: Boolean = true
    override val grantsLaunchUriPermissions = false
    override val acceptsGraphicsExtras = false

    override fun prepareForLaunch(
        context: Context,
        request: ExternalEngineLaunchRequest,
    ): ExternalEngineLaunchResult? = validateGameDirectoryForLaunch(request.gameDirectoryPath)

    internal fun validateGameDirectoryForLaunch(rawPath: String): ExternalEngineLaunchResult? {
        val folder = normalizeGameDirectory(rawPath)
        if (folder.isBlank() || !isValidGameDirectory(folder)) {
            return failureInvalidPath()
        }
        val canonicalDir = resolveCanonicalGameDirectory(folder)
        if (canonicalDir == null || !canonicalDir.startsWith("/storage/") ||
            !isValidGameDirectory(canonicalDir) || !File(canonicalDir).isDirectory
        ) {
            return failureInvalidPath()
        }
        return null
    }

    private fun failureInvalidPath(): ExternalEngineLaunchResult =
        ExternalEngineLaunchResult.failure(
            ExternalEngineErrorCode.INVALID_GAME_PATH,
            engineName = displayName,
        )

    override fun buildLaunchIntent(context: Context, request: ExternalEngineLaunchRequest): Intent {
        val spec = buildLaunchIntentSpec(request)
        return Intent(spec.action).setComponent(ComponentName(spec.packageName, spec.launchActivity)).apply {
            spec.extras.forEach { (key, value) -> putExtra(key, value) }
        }
    }

    internal data class LaunchIntentSpec(
        val action: String,
        val packageName: String,
        val launchActivity: String,
        val extras: Map<String, String>,
    )

    /** 宿主使用裸 key extras（`GAME_DIR` / 可选 `GAME`），不走主 App 的 `com.tyranor.next.extra.*` 协议。 */
    internal fun buildLaunchIntentSpec(request: ExternalEngineLaunchRequest): LaunchIntentSpec {
        val extras = linkedMapOf(
            Ai5HostContract.EXTRA_GAME_DIR to canonicalGameDirectory(normalizeGameDirectory(request.gameDirectoryPath)),
        )
        launchGameId(request.launchTarget)?.let { extras[Ai5HostContract.EXTRA_GAME] = it }
        return LaunchIntentSpec(
            action = action,
            packageName = packageName,
            launchActivity = Ai5HostContract.LAUNCH_ACTIVITY,
            extras = extras,
        )
    }

    /** 扫描把 `--game` 档案 id 存于 `launchTarget`；只有受支持档案才下发 `GAME`。 */
    internal fun launchGameId(launchTarget: String?): String? =
        launchTarget?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in Ai5HostContract.SUPPORTED_GAME_IDS }

    internal fun isValidGameDirectory(folder: String): Boolean {
        if (folder.isEmpty() || folder == "/" || folder.equals("/storage", ignoreCase = true) ||
            folder.equals("/storage/emulated/0", ignoreCase = true) || folder.endsWith(' ') ||
            folder.any { it == '\u0000' || it.isISOControl() }
        ) return false
        if (!folder.startsWith('/')) return false
        val segments = folder.split('/', '\\')
        if (segments.any { it == "." || it == ".." }) return false
        val normalizedSegments = segments.filter { it.isNotEmpty() }.map { it.lowercase(Locale.ROOT) }
        if (normalizedSegments.isEmpty()) return false
        val hostPkg = Ai5HostContract.PACKAGE.lowercase(Locale.ROOT)
        for (i in 0 until normalizedSegments.size - 1) {
            if (normalizedSegments[i] == "android") {
                when (normalizedSegments[i + 1]) {
                    "obb" -> return false
                    "data" -> if (normalizedSegments.getOrNull(i + 2) != hostPkg) return false
                }
            }
        }
        return true
    }

    internal fun normalizeGameDirectory(raw: String): String =
        raw.trimEnd('/').ifEmpty { if (raw.startsWith("/")) "/" else "" }

    internal fun resolveCanonicalGameDirectory(folder: String): String? =
        runCatching { File(folder).canonicalFile.path }
            .map(::normalizeGameDirectory)
            .getOrNull()

    internal fun canonicalGameDirectory(folder: String): String =
        resolveCanonicalGameDirectory(folder) ?: folder
}

/** AI5WIN 宿主 APK 的 Intent 协议键；两端（本 App 与宿主仓库 SIRENA-Core/Tyranor-Next-AI5WIN）各持一份常量，改动须同步。 */
internal object Ai5HostContract {
    const val ENGINE_ID = "ai5win"
    const val PACKAGE = "com.tyranor.next.ai5"
    const val LAUNCH_ACTIVITY = "com.tyranor.next.ai5.Ai5LaunchActivity"
    const val ACTION_LAUNCH = "com.tyranor.next.action.LAUNCH_AI5"
    const val MINIMUM_VERSION_CODE = 3L

    /** Tyranor-Next-AI5WIN 当前固定发布签名证书 SHA-256（v0.1.2 同证书）；更换宿主签名密钥时须同步更新。 */
    val PUBLISHER_CERT_SHA256: Set<String> = setOf(
        "8026fe474711003f4bf2c3223abb03cf72b37d46bf3af4083fb57d342dce9ab7",
    )

    const val EXTRA_GAME_DIR = "GAME_DIR"
    const val EXTRA_GAME = "GAME"

    /** 与宿主 ai5-sdl2 release 构建 `set_game` 支持的 `--game` 值保持一致（单一来源：扫描目录表）。 */
    val SUPPORTED_GAME_IDS: Set<String> = Ai5WinGameCatalog.SUPPORTED_PROFILES
}
