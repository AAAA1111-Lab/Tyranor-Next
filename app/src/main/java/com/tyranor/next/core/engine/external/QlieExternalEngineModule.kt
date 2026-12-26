package com.tyranor.next.core.engine.external

import android.content.Context
import android.content.Intent
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.settings.QlieSettings
import java.io.File
import java.util.Locale

/**
 * QLIE 外置 APK 引擎模块。
 *
 * 宿主为独立 APK（`com.tyranor.next.qlie`），主 App 通过标准 `com.tyranor.next.extra.*`
 * 显式 Intent 与共享存储路径拉起。引擎可选项经 `SETTINGS_JSON` 下发；开启「写入游戏目录
 * SaveData/」时存档落于 `<GAME_DIR>/SaveData/` 并接入统一存档管理，关闭时落于宿主私有目录。
 */
object QlieExternalEngineModule : ExternalEngineModule {
    override val id: String = QlieHostContract.ENGINE_ID
    override val engine: EngineType = EngineType.QLIE
    override val displayName: String = engine.displayName
    override val displayNameRes: Int = R.string.external_qlie_module_name
    override val packageName: String = QlieHostContract.PACKAGE
    override val action: String = QlieHostContract.ACTION_RUN
    override val defaultAlias: String = "internal.qlie"
    override val supportedAliases: Set<String> = setOf(
        "external.qlie",
        defaultAlias,
        "qlie",
        packageName,
    )
    override val distribution = GitHubRelease(
        source = ExternalEngineReleaseSource("SIRENA-Core/Tyranor-Next-QLIE", "v"),
        assetName = "Tyranor-Next-QLIE.apk",
    )
    override val minimumVersionCode: Long = QlieHostContract.MINIMUM_VERSION_CODE

    /** 只接受官方发布签名证书签名的同包名 APK，拒绝占用包名的非官方宿主。 */
    override val publisherCertificateSha256: Set<String> = QlieHostContract.PUBLISHER_CERT_SHA256
    override val requiresGameDirectoryPath: Boolean = true
    override val grantsLaunchUriPermissions = false
    override val acceptsGraphicsExtras = false
    override val supportsExitCallback = true

    override fun prepareForLaunch(
        context: Context,
        request: ExternalEngineLaunchRequest,
    ): ExternalEngineLaunchResult? = validateGameDirectoryForLaunch(request.gameDirectoryPath)

    internal fun validateGameDirectoryForLaunch(
        rawPath: String,
        resolveCanonical: (String) -> String? = ::resolveCanonicalGameDirectory,
        isDirectory: (String) -> Boolean = { File(it).isDirectory },
    ): ExternalEngineLaunchResult? {
        val normalized = normalizeGameDirectory(rawPath)
        if (normalized.isBlank() || !isValidGameDirectory(normalized)) {
            return ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                engineName = displayName,
            )
        }
        val canonical = resolveCanonical(normalized)
        if (canonical == null || !isValidGameDirectory(canonical) || !isDirectory(canonical)) {
            return ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                engineName = displayName,
            )
        }
        return null
    }

    override fun buildLaunchIntent(context: Context, request: ExternalEngineLaunchRequest): Intent {
        val spec = buildLaunchIntentSpec(
            request = request,
            locale = AppLocaleController.engineUiLanguageTag(context),
            callbackPackage = context.applicationContext.packageName,
        )
        return Intent(spec.action)
            .setClassName(spec.packageName, spec.launchActivity)
            .apply {
                spec.extras.forEach { (key, value) ->
                    if (value is Int) putExtra(key, value) else putExtra(key, value as String)
                }
            }
    }

    internal data class LaunchIntentSpec(
        val action: String,
        val packageName: String,
        val launchActivity: String,
        val extras: Map<String, Any>,
    )

    internal fun buildLaunchIntentSpec(
        request: ExternalEngineLaunchRequest,
        locale: String,
        resolved: QlieSettings = request.resolvedSettings?.qlie ?: QlieSettings.Defaults,
        callbackPackage: String = "",
    ): LaunchIntentSpec {
        val canonicalDir = canonicalGameDirectory(normalizeGameDirectory(request.gameDirectoryPath))
        val gameId = request.game.uri.ifBlank { canonicalDir }
        val settings = resolved.withFallback(QlieSettings.Defaults)
        val extras = linkedMapOf<String, Any>(
            QlieHostContract.EXTRA_PROTOCOL_VERSION to QlieHostContract.PROTOCOL_VERSION,
            QlieHostContract.EXTRA_ENGINE to id,
            QlieHostContract.EXTRA_GAME_ID to gameId,
            QlieHostContract.EXTRA_GAME_NAME to
                request.game.title.trim().take(QlieHostContract.MAX_TITLE_LENGTH),
            QlieHostContract.EXTRA_GAME_DIR to canonicalDir,
            QlieHostContract.EXTRA_SETTINGS_JSON to settings.toLaunchJson().toString(),
            QlieHostContract.EXTRA_LOCALE to locale,
        )
        val token = request.exitToken?.trim().orEmpty()
        val pkg = callbackPackage.trim()
        if (QlieHostContract.isValidExitToken(token) && pkg.isNotEmpty() && QlieHostContract.isValidGameId(gameId)) {
            extras[QlieHostContract.EXTRA_EXIT_TOKEN] = token
            extras[QlieHostContract.EXTRA_EXIT_CALLBACK_PACKAGE] = pkg
        }
        return LaunchIntentSpec(
            action = action,
            packageName = packageName,
            launchActivity = QlieHostContract.LAUNCH_ACTIVITY,
            extras = extras,
        )
    }

    internal fun isValidGameDirectory(folder: String): Boolean {
        if (folder.isEmpty() || folder == "/" || folder.any { it == '\u0000' || it.isISOControl() }) return false
        if (!folder.startsWith("/storage/")) return false
        val segments = folder.split('/', '\\')
        if (segments.any { it == "." || it == ".." }) return false
        val normalizedSegments = segments.filter { it.isNotEmpty() }.map { it.lowercase(Locale.ROOT) }
        // 至少位于 /storage/<volume>/<dir>；拦截 /storage、/storage/emulated、/storage/<volume> 根，
        // 以及 /storage/emulated/<uid>（主用户/工作资料/多用户）与 /storage/self/primary 根。
        if (normalizedSegments.size < 3 || normalizedSegments[0] != "storage") return false
        if (normalizedSegments.size == 3 &&
            ((normalizedSegments[1] == "emulated" && normalizedSegments[2].all(Char::isDigit)) ||
                (normalizedSegments[1] == "self" && normalizedSegments[2] == "primary"))
        ) {
            return false
        }
        for (i in 0 until normalizedSegments.size - 1) {
            if (normalizedSegments[i] == "android" &&
                (normalizedSegments[i + 1] == "data" || normalizedSegments[i + 1] == "obb")
            ) {
                return false
            }
        }
        return true
    }

    internal fun normalizeGameDirectory(raw: String): String {
        var normalized = raw
        val isWindowsRoot = normalized.length >= 3 &&
            normalized[0].isLetter() &&
            normalized[1] == ':' &&
            (normalized[2] == '/' || normalized[2] == '\\')
        while (normalized.length > 1 && (normalized.endsWith('/') || normalized.endsWith('\\'))) {
            if (isWindowsRoot && normalized.length == 3) break
            normalized = normalized.substring(0, normalized.length - 1)
        }
        return normalized
    }

    internal fun resolveCanonicalGameDirectory(folder: String): String? = try {
        normalizeGameDirectory(File(folder).canonicalFile.path)
    } catch (_: java.io.IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    internal fun canonicalGameDirectory(folder: String): String =
        resolveCanonicalGameDirectory(folder) ?: folder
}

/** 宿主启动协议常量，与宿主端 `QlieContract.java` 保持逐字一致，详见 `docs/QLIE宿主启动协议.md`。 */
internal object QlieHostContract {
    const val ENGINE_ID = "qlie"
    const val PACKAGE = "com.tyranor.next.qlie"
    const val LAUNCH_ACTIVITY = "com.tyranor.next.qlie.QlieLaunchActivity"
    const val ACTION_RUN = "com.tyranor.next.qlie.action.RUN"
    const val PROTOCOL_VERSION = 1
    const val MINIMUM_VERSION_CODE = 1L
    const val MAX_TITLE_LENGTH = 200

    /** Tyranor-Next-QLIE 当前固定发布签名证书 SHA-256（v0.1.0 正式发布证书）；更换宿主签名密钥时须同步更新。 */
    val PUBLISHER_CERT_SHA256: Set<String> = setOf(
        "b82f9a11b7ed8656f40b55350cdae5b680fa731ed4ea4997760e314dfaafa88c",
    )

    const val EXTRA_PROTOCOL_VERSION = "com.tyranor.next.extra.PROTOCOL_VERSION"
    const val EXTRA_ENGINE = "com.tyranor.next.extra.ENGINE"
    const val EXTRA_GAME_ID = "com.tyranor.next.extra.GAME_ID"
    const val EXTRA_GAME_NAME = "com.tyranor.next.extra.GAME_NAME"
    const val EXTRA_GAME_DIR = "com.tyranor.next.extra.GAME_DIR"
    const val EXTRA_SETTINGS_JSON = "com.tyranor.next.extra.SETTINGS_JSON"
    const val EXTRA_LOCALE = "com.tyranor.next.extra.LOCALE"
    const val EXTRA_EXIT_TOKEN = "com.tyranor.next.extra.EXIT_TOKEN"
    const val EXTRA_EXIT_CALLBACK_PACKAGE = "com.tyranor.next.extra.EXIT_CALLBACK_PACKAGE"
    const val MAX_EXIT_TOKEN_LENGTH = 128
    /**
     * SAF 树文档 URI 会对多层 UTF-8 路径进行百分号编码并在 `/tree/` 与 `/document/` 中重复携带，
     * 合法目录路径对应的完整 URI 可超过 4096 字符；上限取 32768 以覆盖完整 `PATH_MAX` 编码且保持有界。
     */
    const val MAX_GAME_ID_LENGTH = 32_768

    fun isValidGameId(gameId: String?): Boolean =
        !gameId.isNullOrBlank() && gameId.length <= MAX_GAME_ID_LENGTH

    fun isValidExitToken(token: String?): Boolean {
        if (token.isNullOrEmpty() || token.length > MAX_EXIT_TOKEN_LENGTH) return false
        return token.all { c ->
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_'
        }
    }
}
