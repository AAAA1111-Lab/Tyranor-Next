package com.tyranor.next.core.engine.external

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.settings.N2SystemSettings
import java.io.File
import java.util.Locale

object N2SystemExternalEngineModule : ExternalEngineModule {
    override val id: String = N2SystemHostContract.ENGINE_ID
    override val engine: EngineType = EngineType.N2SYSTEM
    override val displayName: String = engine.displayName
    override val displayNameRes: Int = R.string.external_n2system_module_name
    override val packageName: String = N2SystemHostContract.PACKAGE
    override val action: String = N2SystemHostContract.ACTION_RUN
    override val defaultAlias: String = EngineScanner.N2SYSTEM_MODULE_ALIAS
    override val supportedAliases: Set<String> = setOf("external.n2system")

    override val distribution = GitHubRelease(
        source = ExternalEngineReleaseSource("SIRENA-Core/Tyranor-Next-N2System", "v"),
        assetName = "Tyranor-Next-N2System.apk",
    )
    override val minimumVersionCode: Long = N2SystemHostContract.MINIMUM_VERSION_CODE
    override val requiresGameDirectoryPath: Boolean = true
    override fun unsupportedSystemMessage(sdk: Int): Int? =
        if (sdk < android.os.Build.VERSION_CODES.R) R.string.external_n2system_requires_android_11 else null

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
        resolved: N2SystemSettings = request.resolvedSettings?.n2system ?: N2SystemSettings.Defaults,
    ): LaunchIntentSpec {
        val canonicalDir = canonicalGameDirectory(normalizeGameDirectory(request.gameDirectoryPath))
        val extras = linkedMapOf<String, Any>(
            N2SystemHostContract.EXTRA_PROTOCOL_VERSION to N2SystemHostContract.PROTOCOL_VERSION,
            N2SystemHostContract.EXTRA_ENGINE to id,
            N2SystemHostContract.EXTRA_GAME_ID to request.game.uri.ifBlank { canonicalDir },
            N2SystemHostContract.EXTRA_GAME_NAME to
                request.game.title.trim().takeIf { it.length <= N2SystemHostContract.MAX_TITLE_LENGTH }.orEmpty(),
            N2SystemHostContract.EXTRA_GAME_DIR to canonicalDir,
            N2SystemHostContract.EXTRA_SETTINGS_JSON to resolved.withFallback(N2SystemSettings.Defaults).toJson().toString(),
            N2SystemHostContract.EXTRA_LOCALE to locale,
        )
        return LaunchIntentSpec(
            action = action,
            packageName = packageName,
            launchActivity = N2SystemHostContract.LAUNCH_ACTIVITY,
            extras = extras,
        )
    }

    internal fun isValidGameDirectory(folder: String): Boolean {
        if (folder.equals("/storage", ignoreCase = true) ||
            folder.equals("/storage/emulated/0", ignoreCase = true)
        ) return false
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

internal object N2SystemHostContract {
    const val ENGINE_ID = "n2system"
    const val PACKAGE = "com.tyranor.next.n2system"
    const val LAUNCH_ACTIVITY = "com.tyranor.next.n2system.N2SystemLaunchActivity"
    const val ACTION_RUN = "com.tyranor.next.n2system.action.RUN"
    const val PROTOCOL_VERSION = 1
    const val MINIMUM_VERSION_CODE = 1L
    const val MAX_TITLE_LENGTH = 200

    const val EXTRA_PROTOCOL_VERSION = "com.tyranor.next.extra.PROTOCOL_VERSION"
    const val EXTRA_ENGINE = "com.tyranor.next.extra.ENGINE"
    const val EXTRA_GAME_ID = "com.tyranor.next.extra.GAME_ID"
    const val EXTRA_GAME_NAME = "com.tyranor.next.extra.GAME_NAME"
    const val EXTRA_GAME_DIR = "com.tyranor.next.extra.GAME_DIR"
    const val EXTRA_SETTINGS_JSON = "com.tyranor.next.extra.SETTINGS_JSON"
    const val EXTRA_LOCALE = "com.tyranor.next.extra.LOCALE"
}
