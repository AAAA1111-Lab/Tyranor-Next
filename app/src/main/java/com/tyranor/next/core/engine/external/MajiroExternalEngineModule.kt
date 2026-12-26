package com.tyranor.next.core.engine.external

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.settings.MajiroSettings
import java.io.File
import java.util.Locale

/** 仅发送标准协议。Minori 还要兼容旧参数，两者的请求校验与字段演进独立，故不共用启动基类。 */
object MajiroExternalEngineModule : ExternalEngineModule {
    override val id: String = MajiroHostContract.ENGINE_ID
    override val engine: EngineType = EngineType.MAJIRO
    override val displayName: String = engine.displayName
    override val displayNameRes: Int = R.string.external_majiro_module_name
    override val packageName: String = MajiroHostContract.PACKAGE
    override val action: String = MajiroHostContract.ACTION_RUN
    override val defaultAlias: String = EngineScanner.MAJIRO_MODULE_ALIAS
    override val supportedAliases: Set<String> = setOf("external.majiro")

    override val distribution = GitHubRelease(
        source = ExternalEngineReleaseSource("SIRENA-Core/Tyranor-Next-Majiro", "v"),
        assetName = "Tyranor-Next-Majiro.apk",
    )
    override val minimumVersionCode: Long = MajiroHostContract.MINIMUM_VERSION_CODE
    override val requiresGameDirectoryPath: Boolean = true
    override fun unsupportedSystemMessage(sdk: Int): Int? =
        if (sdk < android.os.Build.VERSION_CODES.R) R.string.external_majiro_requires_android_11 else null

    override val grantsLaunchUriPermissions = false
    override val acceptsGraphicsExtras = false

    override fun prepareForLaunch(
        context: Context,
        request: ExternalEngineLaunchRequest,
    ): ExternalEngineLaunchResult? = validateGameDirectoryForLaunch(request.gameDirectoryPath)

    internal fun validateGameDirectoryForLaunch(rawPath: String): ExternalEngineLaunchResult? {
        val folder = normalizeGameDirectory(rawPath)
        if (folder.isBlank() || !isValidGameDirectory(folder)) {
            return ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                engineName = displayName,
            )
        }
        val canonicalDir = resolveCanonicalGameDirectory(folder)
        if (canonicalDir == null || !canonicalDir.startsWith("/storage/") ||
            !isValidGameDirectory(canonicalDir) || !File(canonicalDir).isDirectory
        ) {
            return ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                engineName = displayName,
            )
        }
        return null
    }

    override fun buildLaunchIntent(context: Context, request: ExternalEngineLaunchRequest): Intent {
        val spec = buildLaunchIntentSpec(request, AppLocaleController.engineUiLanguageTag(context))
        return Intent(spec.action)
            .setComponent(ComponentName(spec.packageName, spec.launchActivity))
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
        resolved: MajiroSettings = request.resolvedSettings?.majiro ?: MajiroSettings.Defaults,
    ): LaunchIntentSpec {
        val canonicalDir = canonicalGameDirectory(normalizeGameDirectory(request.gameDirectoryPath))
        val settings = resolved.withFallback(MajiroSettings.Defaults)
        // 不下发 GAME_KEY 与 LAUNCH_TARGET：存档身份和入口由宿主解析作品后决定。
        val extras = linkedMapOf<String, Any>(
            MajiroHostContract.EXTRA_PROTOCOL_VERSION to MajiroHostContract.PROTOCOL_VERSION,
            MajiroHostContract.EXTRA_ENGINE to id,
            MajiroHostContract.EXTRA_GAME_ID to request.game.uri.ifBlank { canonicalDir },
            MajiroHostContract.EXTRA_GAME_NAME to
                request.game.title.trim().takeIf { it.length <= MajiroHostContract.MAX_TITLE_LENGTH }.orEmpty(),
            MajiroHostContract.EXTRA_GAME_DIR to canonicalDir,
            MajiroHostContract.EXTRA_SETTINGS_JSON to settings.toJson().toString(),
            MajiroHostContract.EXTRA_LOCALE to locale,
        )
        return LaunchIntentSpec(
            action = action,
            packageName = packageName,
            launchActivity = MajiroHostContract.LAUNCH_ACTIVITY,
            extras = extras,
        )
    }

    internal fun isValidGameDirectory(folder: String): Boolean {
        if (folder.isEmpty() || folder == "/" || folder.any { it == '\u0000' || it.isISOControl() }) return false
        if (!folder.startsWith('/') && !File(folder).isAbsolute) return false
        val segments = folder.split('/', '\\')
        if (segments.any { it == "." || it == ".." }) return false
        val normalizedSegments = segments.filter { it.isNotEmpty() }.map { it.lowercase(Locale.ROOT) }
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
        return if (raw == "/") raw else raw.trimEnd('/')
    }

    internal fun resolveCanonicalGameDirectory(folder: String): String? =
        runCatching { File(folder).canonicalFile.path }
            .map(::normalizeGameDirectory)
            .getOrNull()

    internal fun canonicalGameDirectory(folder: String): String =
        resolveCanonicalGameDirectory(folder) ?: folder
}

/** 宿主启动协议，字段语义见 `docs/Majiro宿主启动协议.md`。 */
internal object MajiroHostContract {
    const val ENGINE_ID = "majiro"
    const val PACKAGE = "com.tyranor.next.majiro"
    const val LAUNCH_ACTIVITY = "com.tyranor.next.majiro.MajiroLaunchActivity"
    const val ACTION_RUN = "com.tyranor.next.majiro.action.RUN"
    const val PROTOCOL_VERSION = 1
    const val MINIMUM_VERSION_CODE = 3L
    const val MAX_TITLE_LENGTH = 200

    const val EXTRA_PROTOCOL_VERSION = "com.tyranor.next.extra.PROTOCOL_VERSION"
    const val EXTRA_ENGINE = "com.tyranor.next.extra.ENGINE"
    const val EXTRA_GAME_ID = "com.tyranor.next.extra.GAME_ID"
    const val EXTRA_GAME_NAME = "com.tyranor.next.extra.GAME_NAME"
    const val EXTRA_GAME_DIR = "com.tyranor.next.extra.GAME_DIR"
    const val EXTRA_SETTINGS_JSON = "com.tyranor.next.extra.SETTINGS_JSON"
    const val EXTRA_LOCALE = "com.tyranor.next.extra.LOCALE"
}
