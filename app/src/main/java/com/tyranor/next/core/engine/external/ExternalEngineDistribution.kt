package com.tyranor.next.core.engine.external

/** 只声明交给外部应用打开的地址，查更与获取是两种独立操作。 */
sealed interface ExternalEngineDistribution {
    val installUrl: String
}

data class GitHubRelease(
    val source: ExternalEngineReleaseSource,
    val assetName: String,
) : ExternalEngineDistribution {
    override val installUrl: String get() = "${source.releasesUrl}/latest/download/$assetName"
}

/** 固定 APK 直链或由运行时自行维护的发布页。 */
data class ExternalLink(override val installUrl: String) : ExternalEngineDistribution

enum class ExternalModuleAction { Install, Update }

/** 保留用户选中的版本与游戏目标，避免按同包名或引擎的首个版本反查。 */
data class ExternalModuleTarget(val module: ExternalEngineModule, val launchTarget: String? = null) {
    internal fun url(action: ExternalModuleAction, sdk: Int = android.os.Build.VERSION.SDK_INT): String? {
        if (module.unsupportedSystemMessage(sdk) != null) return null
        return when (action) {
            ExternalModuleAction.Install -> module.installUrl
            ExternalModuleAction.Update -> module.updateSource?.releasesUrl
        }
    }
}
