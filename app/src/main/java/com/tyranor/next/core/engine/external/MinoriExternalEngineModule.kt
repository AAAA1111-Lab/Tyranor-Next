package com.tyranor.next.core.engine.external

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.settings.PerGameSettingsStore
import java.io.File
import java.util.Locale

/**
 * Minori（ReMinori，PAZ / Musica）外置 APK 引擎模块。
 *
 * 宿主为独立 APK（`com.tyranor.next.minori`），主 App 通过显式 Intent 与共享存储路径拉起，
 * 存档由宿主保存在其应用内部私有目录（`filesDir/games/<GAME_KEY>/userdata/`）。
 * 启动协议集中在本文件和 [MinoriHostContract] 内。
 *
 * 本模块不维护作品清单：任何识别为 Minori 的目录都以 `PROFILE=auto` 交给宿主，
 * 由宿主解析作品身份、派生 `GAME_KEY` 并判断能否运行。
 */
object MinoriExternalEngineModule : ExternalEngineModule {
    override val id: String = MinoriHostContract.ENGINE_ID
    override val engine: EngineType = EngineType.MINORI
    override val displayName: String = engine.displayName
    override val displayNameRes: Int = R.string.external_minori_module_name
    override val packageName: String = MinoriHostContract.PACKAGE
    override val action: String = MinoriHostContract.ACTION_RUN
    override val defaultAlias: String = "internal.minori"
    override val supportedAliases: Set<String> = setOf("external.minori")

    override val updateSource = ExternalEngineReleaseSource("SIRENA-Core/Tyranor-Next-Minori", "v")
    override val installUrl: String = "${updateSource.releasesUrl}/latest/download/Tyranor-Next-Minori.apk"
    override val minimumVersionCode: Long = MinoriHostContract.MINIMUM_VERSION_CODE
    override val requiresGameDirectoryPath: Boolean = true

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
        if (canonicalDir == null || !isValidGameDirectory(canonicalDir) || !File(canonicalDir).isDirectory) {
            return ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                engineName = displayName,
            )
        }
        return null
    }

    override fun buildLaunchIntent(context: Context, request: ExternalEngineLaunchRequest): Intent {
        val spec = buildLaunchIntentSpec(
            request,
            PerGameSettingsStore.getStr(context, request.game.uri, PerGameSettingsStore.F_MINORI_LANGUAGE),
        )
        return Intent(spec.action)
            .setPackage(spec.packageName)
            .setComponent(ComponentName(spec.packageName, spec.launchActivity))
            .apply {
                spec.extras.forEach { (key, value) -> putExtra(key, value) }
            }
    }

    internal data class LaunchIntentSpec(
        val action: String,
        val packageName: String,
        val launchActivity: String,
        val extras: Map<String, String>,
    )

    internal fun buildLaunchIntentSpec(
        request: ExternalEngineLaunchRequest,
        language: String? = null,
    ): LaunchIntentSpec {
        val canonicalDir = canonicalGameDirectory(normalizeGameDirectory(request.gameDirectoryPath))
        val title = request.game.title.trim().take(MinoriHostContract.MAX_TITLE_LENGTH)
        val extras = linkedMapOf(
            MinoriHostContract.EXTRA_GAME_DIR to canonicalDir,
            MinoriHostContract.EXTRA_PROFILE to MinoriHostContract.PROFILE_AUTO,
            MinoriHostContract.EXTRA_LANGUAGE to normalizeLanguage(language),
        )
        if (title.isNotEmpty()) {
            extras[MinoriHostContract.EXTRA_TITLE] = title
        }
        return LaunchIntentSpec(
            action = action,
            packageName = packageName,
            launchActivity = MinoriHostContract.LAUNCH_ACTIVITY,
            extras = extras,
        )
    }

    internal fun isValidGameDirectory(folder: String): Boolean {
        if (folder.isEmpty() || folder == "/" || folder.any { it == '\u0000' || it.isISOControl() }) return false
        val isAbsoluteUnix = folder.startsWith('/')
        val isAbsoluteWindows = folder.length >= 3 &&
            folder[0].isLetter() &&
            folder[1] == ':' &&
            (folder[2] == '/' || folder[2] == '\\')
        if (!isAbsoluteUnix && !isAbsoluteWindows) return false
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

    internal fun resolveCanonicalGameDirectory(folder: String): String? =
        runCatching { File(folder).canonicalFile.path }
            .map(::normalizeGameDirectory)
            .getOrNull()

    internal fun canonicalGameDirectory(folder: String): String =
        resolveCanonicalGameDirectory(folder) ?: folder

    /** 单游戏语言覆盖归一：未设置或未知值一律按 `auto`（有汉化进中文版，没有进原版）。 */
    internal fun normalizeLanguage(raw: String?): String = when (raw) {
        MinoriHostContract.LANGUAGE_JA, MinoriHostContract.LANGUAGE_ZH_CN -> raw
        else -> MinoriHostContract.LANGUAGE_AUTO
    }
}

internal object MinoriHostContract {
    const val ENGINE_ID = "minori"
    const val PACKAGE = "com.tyranor.next.minori"
    const val LAUNCH_ACTIVITY = "com.tyranor.next.minori.MinoriLaunchActivity"
    const val ACTION_RUN = "com.tyranor.next.minori.action.RUN"
    const val MINIMUM_VERSION_CODE = 2L
    const val PROFILE_AUTO = "auto"
    const val LANGUAGE_AUTO = "auto"
    const val LANGUAGE_JA = "ja"
    const val LANGUAGE_ZH_CN = "zh-CN"
    const val MAX_TITLE_LENGTH = 200

    private const val EXTRA_PREFIX = "com.tyranor.next.minori.extra."
    const val EXTRA_GAME_DIR = "${EXTRA_PREFIX}GAME_DIR"
    const val EXTRA_TITLE = "${EXTRA_PREFIX}TITLE"
    const val EXTRA_PROFILE = "${EXTRA_PREFIX}PROFILE"
    const val EXTRA_LANGUAGE = "${EXTRA_PREFIX}LANGUAGE"
}
