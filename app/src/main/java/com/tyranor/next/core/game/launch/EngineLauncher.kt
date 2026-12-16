package com.tyranor.next.core.game.launch

import android.Manifest
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import bridge.PrimaryStorageRoot
import com.akira.tyranoemu.remote.Kirikiroid139
import com.core.diagnostics.DiagnosticDetails
import com.core.diagnostics.DiagnosticSeverity
import com.core.engine.EngineSessionRegistry
import com.core.engine.LaunchContract
import com.core.engine.PlayerOrientationTrampolineActivity
import com.core.nativeplugin.NativeRuntimePack
import com.core.rpgmaker.RpgMakerActivity
import com.core.tyrano.TyranoActivity
import com.core.xsys4.Xs4AuditActivity
import com.core.xsys4.Xs4Entry
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.builtin.BuiltinEngineRegistry
import com.tyranor.next.core.engine.builtin.BuiltinPrepareRequest
import com.tyranor.next.core.engine.builtin.BuiltinPrepareResult
import com.tyranor.next.core.engine.builtin.dispatchBuiltinLaunch
import com.tyranor.next.core.engine.builtin.ethornellStorageRoot
import com.tyranor.next.core.engine.builtin.putXs4LaunchOptions
import com.tyranor.next.core.engine.external.EmulatorLaunchStyle
import com.tyranor.next.core.engine.external.EmulatorTarget as ExternalEmulatorTarget
import com.tyranor.next.core.engine.external.ExternalEmulatorLauncher
import com.tyranor.next.core.engine.external.ExternalEmulatorRegistry
import com.tyranor.next.core.engine.external.ExternalEngineLaunchRequest
import com.tyranor.next.core.engine.external.ExternalEngineLauncher
import com.tyranor.next.core.engine.external.ExternalEngineModuleRegistry
import com.tyranor.next.core.engine.external.WinlatorContract
import com.tyranor.next.core.engine.graphics.GraphicsLaunchPolicy
import com.tyranor.next.core.engine.graphics.putDisabledGraphicsRequest
import com.tyranor.next.core.engine.graphics.putGraphicsExtras
import com.tyranor.next.core.engine.graphics.putGraphicsPolicyExtras
import com.tyranor.next.core.engine.plugin.EnginePluginBootstrap
import com.tyranor.next.core.engine.runtime.RuntimeModuleBindings
import com.tyranor.next.core.engine.runtime.RuntimeModuleDescriptor
import com.tyranor.next.core.engine.runtime.RuntimeModuleDiscoveryResult
import com.tyranor.next.core.engine.runtime.RuntimeModuleLaunchResult
import com.tyranor.next.core.engine.runtime.RuntimeModuleLauncher
import com.tyranor.next.core.engine.runtime.RuntimeModuleRegistry
import com.tyranor.next.core.game.manual.AndroidAppGames
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.dossier.GameDossiers
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.GameSaveException
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.save.RpgSaveFormat
import com.tyranor.next.core.game.save.RpgSaveFormatConverter
import com.tyranor.next.core.game.save.RpgSavePendingStore
import com.tyranor.next.core.game.save.RpgSaveSync
import com.tyranor.next.core.game.save.RpgSaveSyncState
import com.tyranor.next.core.game.save.SaveErrorCode
import com.tyranor.next.core.game.save.sync.SAVE_DIRECTORY_KEY_PREFIX
import com.tyranor.next.core.game.save.sync.SaveSyncError
import com.tyranor.next.core.game.save.sync.SaveSyncException
import com.tyranor.next.core.game.save.sync.SaveSyncLaunchAdmission
import com.tyranor.next.core.game.save.sync.SaveSyncLocks
import com.tyranor.next.core.game.save.sync.SaveSyncRuntime
import com.tyranor.next.core.game.save.sync.missingRequiredSaveKey
import com.tyranor.next.core.game.save.sync.requiresPhysicalSaveHandoff
import com.tyranor.next.core.game.save.sync.storagePermissionCandidate
import com.tyranor.next.core.game.save.sync.withSaveSyncLaunchAdmission
import com.tyranor.next.core.game.scan.RenPyVersionDetector
import com.tyranor.next.core.game.storage.AllFilesAccess
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.game.storage.SystemNnnCopyStore
import com.tyranor.next.core.game.storage.SystemNnnGameDirectory
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.input.InputRemapRepository
import com.tyranor.next.core.settings.AppIconSwitcher
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.core.settings.EffectiveEngineSettings
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.GraphicsCapabilities
import com.tyranor.next.core.settings.GraphicsFamily
import com.tyranor.next.core.settings.GraphicsSettings
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.core.settings.ResolvedEngineSettings
import com.tyranor.next.core.theme.ThemeColorPayload
import com.tyranor.next.core.theme.ThemeColorPayloadStore
import com.tyranor.next.core.unpack.ArtemisPfsUnpacker
import com.tyranor.runtime.systemnnn.SystemNnnHost
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object EngineLauncher {
    private const val TAG = "EngineLauncher"

    /** 承载输入重映射（虚拟按键 + 手柄映射）的 Web 系引擎：旧触屏手柄数据迁移仅对这些引擎触发。 */
    private val WEB_INPUT_ENGINES = setOf(
        EngineType.RPG_MV, EngineType.RPG_MZ, EngineType.TYRANO,
        EngineType.VN, EngineType.WEB_OTHER,
    )

    // 前台兜底回写：引擎 finish 后约 500ms 才杀进程，轮询等待其退出的间隔与上限
    private const val SESSION_EXIT_POLL_MS = 400L
    private const val SESSION_EXIT_MAX_ATTEMPTS = 8
    private const val CMVS_TRAMPOLINE_FORWARD_TIMEOUT_MS = 2_000L

    /** 全量内置 `singleInstance` 宿主 Activity 类名 → 进程后缀，用于校验宿主进程存活。 */
    internal val SINGLE_INSTANCE_HOST_PROCESSES: Map<String, String> = mapOf(
        Kirikiroid139::class.java.name to ":kirikiri2",
        "com.akira.tyranoemu.remote.Kirikiroid134" to ":kirikiri2",
        "com.core.krkrwgpu3.KrkrWgpu3Activity" to ":krkrwgpu3",
        TyranoActivity::class.java.name to ":tyrano",
        RpgMakerActivity::class.java.name to ":rpgmaker",
        "com.akira.tyranoemu.remote.ArtemisActivityV1" to ":artemis",
        "com.akira.tyranoemu.remote.ArtemisActivityV2" to ":artemis.compat",
        "com.akira.tyranoemu.remote.ArtemisActivityV6" to ":artemis.v6",
        "com.akira.tyranoemu.remote.ArtemisActivityClean" to ":artemis.clean",
        "com.core.siglus.SiglusActivity" to ":siglus",
        "com.core.ethornell.EthornellActivity" to ":ethornell",
        "com.core.cmvs.CmvsActivity" to ":cmvs",
        "com.core.fvp.FvpActivity" to ":fvp",
        "com.core.sena.SenaActivity" to ":sena",
        "com.core.games.FramebufferGameActivity" to ":fbgames",
        "com.core.xsys35.Xs35Activity" to ":xsys35",
        "com.core.xsys4.Xs4Activity" to ":xsys4",
        Xs4AuditActivity::class.java.name to ":xsys4audit",
        "com.yuri.onscripter.ONScripter" to ":ons",
    )

    private class LaunchMultiWindowOverride(val value: Boolean) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<LaunchMultiWindowOverride>
    }

    @Volatile
    private var backgroundFailureNotifier: ((LaunchResult.Failure) -> Unit)? = null

    /** 主进程 Application 启动时注册：调用方协程已取消（如快捷方式冷启销毁）时的异步失败分发兜底。 */
    fun setBackgroundFailureNotifier(notifier: (LaunchResult.Failure) -> Unit) {
        backgroundFailureNotifier = notifier
    }

    private fun dispatchBackgroundLaunchFailure(failure: LaunchResult.Failure) {
        val notifier = backgroundFailureNotifier
        if (notifier != null) {
            notifier(failure)
        } else {
            LaunchFailureBus.publishIfObserved(failure)
        }
    }

    private fun resolveMultiWindowMode(context: Context, override: Boolean? = null): Boolean? =
        override
            ?: AppLocaleController.findActivity(context)?.isInMultiWindowMode
            ?: LaunchOrientationMonitor.currentInMultiWindowMode()

    /** 支持的引擎列表（用于引擎页展示）。按名称长度从大到小排列。 */
    val supportedEngines: List<EngineType> = listOf(
        EngineType.KIRIKIRI,
        EngineType.ONS,
        EngineType.TYRANO,
        EngineType.RPGMAKER,
        EngineType.RPG_MV,
        EngineType.RPG_MZ,
        EngineType.VN,
        EngineType.WEB_OTHER,
        EngineType.ARTEMIS,
        EngineType.SIGLUS,
        EngineType.REALLIVE,
        EngineType.AVG32,
        EngineType.XSYS35,
        EngineType.XSYS4,
        EngineType.SYSTEMNNN,
        EngineType.UK2,
        EngineType.FVP,
        EngineType.ETHORNELL,
        EngineType.CMVS,
        EngineType.SOFTPAL,
        EngineType.RENPY,
        EngineType.RUFFLE,
        EngineType.GODOT3,
        EngineType.GODOT4,
        EngineType.IMPACTO,
        EngineType.EASYRPG,
        EngineType.SHIINARIO,
        EngineType.AGE,
        EngineType.MINORI,
        EngineType.MAJIRO,
        // YURIS 走外置宿主；CatSystem2 经外置 Winlator（GAL 分组），引擎页条目点击进入引擎专属弹窗
        EngineType.YURIS,
        EngineType.CATSYSTEM2,
        // PSP/Switch 不参与内置/外置 APK 链路，仅用于引擎页「主机系列」展示与外置模拟器跳转
        EngineType.PSP,
        EngineType.NINTENDO_SWITCH,
        // ANDROID_APP 为手动添加的直接跳转条目（无运行时/设置/存档），故不收录、不出现在引擎页
    ).sortedByDescending { it.displayName.length }

    /** Artemis 补丁确认弹窗的用户选择：
     *  本次 = 仅当次应用；总是 = 记住为全局 auto；不再 = 记住为全局 off。 */
    enum class ArtemisPatchChoice { ONCE, ALWAYS, NEVER }

    /** 尝试启动游戏。返回类型化结果（P0-6）；[LaunchResult.Success] 表示成功发起。
     *  [patchChoice] 为 Artemis 补丁确认弹窗（见 [needsArtemisPatchConfirm]）的选择结果。
     *  全链路（SAF 查询/文件扫描/patch 与 Steam overlay 写盘/PFS 解包）均为重 IO，
     *  统一切到 IO 线程执行，避免大游戏目录/慢存储上阻塞调用方主线程导致 ANR。 */
    suspend fun launch(
        context: Context,
        game: ScanGame,
        patchChoice: ArtemisPatchChoice? = null,
        inMultiWindowMode: Boolean? = null,
    ): LaunchResult {
        LaunchFailureBus.clear()
        val entry = RuntimeModuleBindings.builtInSystemNnn(game)
        val runLaunch: suspend () -> LaunchResult = {
            withLaunchDiagnostics(entry.engine) {
            // Runtime save admission and dispatch must consume one discovered module identity.
            val runtimeModule = if (entry.engine == EngineType.RUNTIME_MODULE) {
                when (val discovery = RuntimeModuleRegistry.refresh(context)) {
                    is RuntimeModuleDiscoveryResult.Failure -> return@withLaunchDiagnostics LaunchResult.Failure.RuntimeModuleFailed(
                        RuntimeModuleLaunchResult.StartFailed(discovery.detail),
                    )
                    is RuntimeModuleDiscoveryResult.Success -> Unit
                }
                val module = RuntimeModuleRegistry.find(entry.runtimeModulePackage)
                if (module == null || !module.enabled) {
                    degradeRuntimeModuleGame(context, entry, entry.runtimeModulePackage)
                    return@withLaunchDiagnostics LaunchResult.Failure.RuntimeModuleFailed(
                        if (module == null) RuntimeModuleLaunchResult.ModuleMissing else RuntimeModuleLaunchResult.ModuleDisabled,
                    )
                }
                module
            } else null
            // 同一路径上一份档案的存档没收走之前不启动，避免新游戏读到或改写它。
            if (!GameDossiers.settleSaves(context, entry)) {
                return@withLaunchDiagnostics LaunchResult.Failure.SavePreparationFailed(SaveSyncError.SAVE_UNAVAILABLE)
            }
            suspend fun launchAdmitted(): LaunchResult? = try {
                withSaveSyncLaunchAdmission(
                    resolve = { SaveSyncRuntime.launchAdmission(context, entry) },
                    managed = { admission -> launchManaged(context, entry, patchChoice, admission, runtimeModule) },
                    unmanaged = {
                        recoverSystemNnnSaves(context, entry)
                            ?: launchInternal(context, entry, patchChoice, runtimeModule)
                    },
                )
            } catch (failure: SaveSyncException) {
                LaunchResult.Failure.SavePreparationFailed(failure.code)
            } catch (failure: GameSaveException) {
                if (entry.engine != EngineType.RUNTIME_MODULE) throw failure
                LaunchResult.Failure.SavePreparationFailed(SaveSyncError.SAVE_UNAVAILABLE)
            }
            var result: LaunchResult?
            do {
                currentCoroutineContext().ensureActive()
                if (entry.engine == EngineType.SOFTPAL) {
                    val currentGame = EngineSessionRegistry.currentLiveGame(context, EngineSessionRegistry.HOST_SENA)
                    if (currentGame != null) {
                        val requestedGame = resolveGameDirectory(context, entry)
                        if (requestedGame == null || !samePath(currentGame, requestedGame)) {
                            return@withLaunchDiagnostics LaunchResult.Failure.SenaAlreadyRunning
                        }
                    }
                }
                result = if (entry.engine == EngineType.SYSTEMNNN) {
                    restoreSystemNnn(context, entry)?.let { return@withLaunchDiagnostics it }
                    prepareSystemNnnResources(context, entry)?.let { return@withLaunchDiagnostics it }
                    // SystemNNN launch and save synchronization share the version checkpoint.
                    SaveSyncLocks.versions(entry.uri) { launchAdmitted() }
                } else launchAdmitted()
            } while (result == null)
            result
            }
        }
        return if (inMultiWindowMode != null) {
            withContext(LaunchMultiWindowOverride(inMultiWindowMode)) { runLaunch() }
        } else {
            runLaunch()
        }
    }

    /** Known directories share the operation fence; unknown directories hold it exclusively. */
    private suspend fun launchManaged(
        context: Context,
        game: ScanGame,
        patchChoice: ArtemisPatchChoice?,
        admission: SaveSyncLaunchAdmission.Directory?,
        runtimeModule: RuntimeModuleDescriptor? = null,
    ): LaunchResult? {
        val directoryKey = admission?.key
        try {
            // A pending selection owns this directory even in manual/pull-only mode.
            // Keep this outside prepareLaunch's best-effort bookkeeping error handler.
            directoryKey?.let { SaveSyncRuntime.requireLaunchAvailable(context, it) }
        } catch (failure: SaveSyncException) {
            return LaunchResult.Failure.SavePreparationFailed(failure.code)
        }
        if (game.engine == EngineType.SYSTEMNNN &&
            SystemNnnGameDirectory.accessible(context, game.uri)?.let(SystemNnnCopyStore::resourcesEvicted) == true
        ) {
            // Cleanup won after the initial check. Recheck the current resource directory.
            return null
        }
        recoverSystemNnnSaves(context, game)?.let { return it }
        // Check before recording this launch's own grace signal.
        val allowXs4LegacyImport = game.engine == EngineType.XSYS4 && directoryKey != null &&
            !SaveSyncRuntime.isGameRunning(context, game)
        var ticket: SaveSyncRuntime.LaunchTicket? = null
        var grace: String? = null
        var dispatched = false
        try {
            ticket = try {
                admission?.let { SaveSyncRuntime.prepareLaunch(context, game, it.key, it.exclusiveMutation) }
            } catch (failure: SaveSyncException) {
                return LaunchResult.Failure.SavePreparationFailed(failure.code)
            }
            // Optional persistence may fail; every actual start still needs a protected handoff.
            grace = SaveSyncRuntime.prepareOptionalLaunchGrace(
                context,
                game,
                directoryKey,
                runtimeModulePackageName = runtimeModule?.takeIf { it.saves != null }?.packageName,
                runtimeSaveFingerprint = runtimeModule?.saves?.fingerprint,
            )
            return launchInternal(
                context,
                game,
                patchChoice,
                runtimeModule,
                directoryKey,
                allowXs4LegacyImport,
            ) {
                dispatched = true
                SaveSyncRuntime.optionalLaunchDispatched(context, game, grace, directoryKey)
            }
        } finally {
            try {
                SaveSyncRuntime.finishLaunch(context, game, ticket, dispatched)
            } finally {
                SaveSyncRuntime.finishOptionalLaunchGrace(context, game, grace, dispatched)
            }
        }
    }

    private fun completeLaunch(context: Context, game: ScanGame, onDispatched: () -> Unit): LaunchResult =
        completeDispatchedGameLaunch(onDispatched, { GameLibraryFacade.recordRecentGame(context, game) }) {
            Log.w(TAG, "Could not record a dispatched game launch", it)
        }

    /**
     * 直接打开内置原生 Kirikiroid2 界面（`originMode`，不携带游戏路径）。
     *
     * 与 Tyranor 原版设置页「启动 Kirikiroid2 v1.3.9」一致：固定使用 1.3.9 宿主
     * （Kirikiroid139）展示原生 KR2 壳的文件浏览器；引擎侧命中 [LaunchContract.ORIGIN_MODE]
     * 后会跳过游戏启动分支（无 Loading 遮罩、不解析 path）。
     */
    suspend fun launchNativeKirikiroidUi(context: Context): LaunchResult = withLaunchDiagnostics(EngineType.KIRIKIRI) { diagnostics ->
        val app = context.applicationContext
        // 原生界面同样需要「所有文件访问」才能浏览共享存储中的游戏目录
        if (AllFilesAccess.isMissing()) {
            return@withLaunchDiagnostics if (AllFilesAccess.openSettings(app)) {
                LaunchResult.Failure.AllFilesAccessRequested
            } else {
                LaunchResult.Failure.AllFilesAccessMissing
            }
        }
        EnginePluginBootstrap.ensureForLaunch(app, EngineType.KIRIKIRI)?.let {
            return@withLaunchDiagnostics LaunchResult.Failure.PluginBootstrapFailed(it)
        }
        val playerOrientation = LaunchOrientationMonitor.resolvePlayerOrientation(context)
        currentCoroutineContext().ensureActive()
        return@withLaunchDiagnostics try {
            val targetIntent = Intent(app, Kirikiroid139::class.java).apply {
                diagnostics.attach(this)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(LaunchContract.ORIGIN_MODE, true)
                putExtra(LaunchContract.UI_LANGUAGE_TAG, AppLocaleController.engineUiLanguageTag(app))
                putGraphicsPolicyExtras(
                    EngineSettingsStore.getGraphicsSettings(app, GraphicsFamily.KR),
                    GraphicsCapabilities.forRuntime(GraphicsFamily.KR, EngineSettingsStore.KERNEL_KIRIKIRI2),
                )
                putExtra(LaunchContract.ORIENTATION, playerOrientation)
                putExtra(LaunchContract.FOCUS, "true")
            }
            val launchIntent = if (hasLiveSingleInstanceHostTask(app, Kirikiroid139::class.java.name)) {
                targetIntent
            } else {
                PlayerOrientationTrampolineActivity.wrapIfNeeded(
                    context = context,
                    targetIntent = targetIntent,
                    targetOrientation = playerOrientation,
                    inMultiWindowMode = resolveMultiWindowMode(context),
                )
            }
            app.startActivity(launchIntent)
            LaunchResult.Success
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            LaunchResult.Failure.StartFailed(t.message)
        }
    }

    /**
     * 正在执行启动流程的 game.uri 集合（覆盖启动前同步到 startActivity 的全过程）。
     * 单飞协调：前台回写在同步前检查此集合——「会话已退出但同一游戏正被拉起」的窗口内
     * 引擎即将开始写存档，回写此时插入会与引擎写入交错（进程内锁约束不了引擎进程）。
     * 登记在启动最前、finally 移除，保证启动失败/取消也恢复一致状态。
     */
    private val launchingUris: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private suspend fun launchInternal(
        context: Context,
        game: ScanGame,
        patchChoice: ArtemisPatchChoice?,
        runtimeModule: RuntimeModuleDescriptor? = null,
        expectedSaveDirectoryKey: String? = null,
        allowXs4LegacyImport: Boolean = false,
        onDispatched: () -> Unit = {},
    ): LaunchResult {
        if (game.engine == EngineType.ETHORNELL) {
            return EthornellOperationGate.exclusive {
                try {
                    launchTracked(
                        context,
                        game,
                        patchChoice,
                        runtimeModule,
                        expectedSaveDirectoryKey,
                        allowXs4LegacyImport,
                        onDispatched,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: java.io.IOException) {
                    LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.SESSION_BUSY)
                } catch (_: SecurityException) {
                    LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.SESSION_BUSY)
                }
            }
        }
        return launchTracked(
            context,
            game,
            patchChoice,
            runtimeModule,
            expectedSaveDirectoryKey,
            allowXs4LegacyImport,
            onDispatched,
        )
    }

    private suspend fun launchTracked(
        context: Context,
        game: ScanGame,
        patchChoice: ArtemisPatchChoice?,
        runtimeModule: RuntimeModuleDescriptor?,
        expectedSaveDirectoryKey: String?,
        allowXs4LegacyImport: Boolean,
        onDispatched: () -> Unit,
    ): LaunchResult {
        launchingUris.add(game.uri)
        try {
            return launchInternalChecked(
                context,
                game,
                patchChoice,
                runtimeModule,
                expectedSaveDirectoryKey,
                allowXs4LegacyImport,
                onDispatched,
            )
        } finally {
            launchingUris.remove(game.uri)
        }
    }

    private suspend fun launchInternalChecked(
        context: Context,
        game: ScanGame,
        patchChoice: ArtemisPatchChoice?,
        runtimeModule: RuntimeModuleDescriptor?,
        expectedSaveDirectoryKey: String?,
        allowXs4LegacyImport: Boolean,
        onDispatched: () -> Unit,
    ): LaunchResult {
        // 旧 PC 条目和未知引擎（含第三方运行时模块卸载/禁用后的降级条目）不再落入 Tyrano 宿主兜底；请用户重新扫描。
        if (game.engine == EngineType.UNKNOWN || game.engine == EngineType.PC) return LaunchResult.Failure.EngineUnknown
        val diagnostics = LaunchDiagnostics.current()
        if (game.engine == EngineType.ETHORNELL) {
            currentCoroutineContext().ensureActive()
            val live = EngineSessionRegistry.currentLiveGame(context, EngineSessionRegistry.HOST_ETHORNELL)
            val alive = EngineSessionRegistry.isHostAlive(context, EngineSessionRegistry.HOST_ETHORNELL)
            val busy = EthornellOperationGate.isBusy(context)
            when (EthornellLaunchPolicy.decide(game.uri, live, alive)) {
                EthornellLaunchPolicy.Action.RESTORE_EXISTING -> return restoreEthornell(context, game).also { if (it == LaunchResult.Success) onDispatched() }
                EthornellLaunchPolicy.Action.BUSY -> return LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.SESSION_BUSY)
                EthornellLaunchPolicy.Action.START_NEW -> if (busy) {
                    return LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.SESSION_BUSY)
                }
            }
        }
        // 手动添加的安卓游戏：无引擎会话/存档/权限前置，按包名直接跳转（必须在目录解析之前分流）
        if (AndroidAppGames.isAndroidApp(game)) {
            return launchAndroidApp(context, game).also { if (it == LaunchResult.Success) onDispatched() }
        }
        // 第三方 APK 运行时模块：按包名交给显式组件启动，不进入目录解析/设置/插件链
        if (game.engine == EngineType.RUNTIME_MODULE) {
            return launchRuntimeModule(context, game, runtimeModule, expectedSaveDirectoryKey, onDispatched)
        }
        // 外置模拟器跳转：PSP / Switch 为 ROM 文件型（不解析目录），
        // CatSystem2 为 Windows 游戏（目录 + 主 exe，经 Winlator 挂载目录）。
        // 已有外置 APK 模块的引擎（含 YU-RIS）优先走原生宿主，不再落入 Winlator。
        ExternalEmulatorRegistry.forEngine(game.engine)
            ?.takeUnless { ExternalEngineModuleRegistry.isExternalEngine(game.engine) }
            ?.let { target ->
                currentCoroutineContext().ensureActive()
                if (target.launchStyle == EmulatorLaunchStyle.WINLATOR_EXTERNAL) {
                    return launchWindowsViaWinlator(context, game, target, onDispatched)
                }
                // PSP：按三级设置的「PPSSPP 版本」解析标准版/黄金版目标；其余目标（Eden）固定
                val resolvedTarget = if (target.supports(EngineType.PSP)) {
                    ExternalEmulatorRegistry.ppssppTarget(
                        EngineSettingsResolver.resolve(context, game, null).ppssppVersion,
                    )
                } else {
                    target
                }
                val result = ExternalEmulatorLauncher.launch(context, resolvedTarget, game.uri)
                if (result.success) {
                    return completeLaunch(context, game, onDispatched)
                }
                return LaunchResult.Failure.ExternalEmulatorFailed(result)
            }
        // 外置模块先于内置目录解析确定路径：文件型入口（SWF）取所在目录，其余保持目录解析
        val defaultModule = ExternalEngineModuleRegistry.moduleForEngine(game.engine)
        val path = if (defaultModule?.launchEntryIsFile == true) {
            resolveLaunchEntryDirectory(context, game)
        } else {
            resolveGameDirectory(context, game)
        }
        // 三级设置（应用级 + 单游戏覆盖）一次性解析，后续 Intent 组装只消费生效值（P0-3）
        val settings = EngineSettingsResolver.resolve(context, game, path)
        defaultModule?.let { defaultModule ->
            // 游戏自带的 script_version 比游戏库里的扫描记录新（接入 8.6 之前的扫描会把 8.6 游戏记成 8.x）；
            // 读不到（如尚未授予存储权限）时沿用扫描记录。
            val scriptRenpyVersion = if (game.engine == EngineType.RENPY) {
                path?.let { RenPyVersionDetector.detectFromScriptVersion(File(it)) }
            } else {
                null
            }
            val configuredRenpyVersion = if (game.engine == EngineType.RENPY) settings.renpyVersion else null
            val module = ExternalEngineModuleRegistry.resolveModule(
                game.engine,
                configuredRenpyVersion,
                detectedRenpyVersion = scriptRenpyVersion ?: game.detectedRenpyVersion,
            ) ?: defaultModule
            // 先确认模块已安装，再走目录/权限门禁：否则未安装时会把用户先送去「所有文件访问」，
            // 真正的缺失原因（应安装模块）反而看不到。
            ExternalEngineLauncher.checkInstallation(context, module, game.launchTarget)?.let { missing ->
                // 例外：Ren'Py 自动选版本却读不到 script_version 时，所选模块只来自可能过期的扫描记录
                // （如只装了 8.6 运行时、库里仍记成 8.5 的游戏）。先申请存储权限，授权后再次启动会重新读取版本。
                if (renpyModuleChoiceUnverified(game.engine, configuredRenpyVersion, scriptRenpyVersion) &&
                    module.requiresGameDirectoryPath && path != null
                ) {
                    requestGameStorageAccess(context, game, path)?.let { return it }
                }
                return LaunchResult.Failure.ExternalModuleFailed(missing)
            }
            if (module.requiresGameDirectoryPath) {
                requestGameStorageAccess(context, game, path)?.let { return it }
                if (path == null) return LaunchResult.Failure.GameDirUnresolved
                if (missingRequiredSaveKey(game.engine, expectedSaveDirectoryKey)) {
                    return LaunchResult.Failure.SavePreparationFailed(SaveSyncError.SAVE_UNAVAILABLE)
                }
            }
            val launchContext = currentCoroutineContext()
            launchContext.ensureActive()
            val result = ExternalEngineLauncher.launch(
                context,
                module,
                ExternalEngineLaunchRequest(
                    game = game,
                    gameDirectoryPath = path.orEmpty(),
                    launchTarget = game.launchTarget,
                    resolvedSettings = settings,
                ),
                    cancellationCheck = { launchContext.ensureActive() },
            )
            if (result.success) {
                return completeLaunch(context, game, onDispatched)
            }
            return LaunchResult.Failure.ExternalModuleFailed(result)
        }
        // SystemNNN already admitted its selected root; an app-private imported copy needs no broad grant.
        if (game.engine != EngineType.SYSTEMNNN) requestGameStorageAccess(context, game, path)?.let { return it }
        if (path == null) return LaunchResult.Failure.GameDirUnresolved
        // Ethornell 的资源根/字体/存档准备由 ethornellAdapter 在下方统一 prepareLaunch 执行；
        // 此前的插件保障对 ETHORNELL 直接返回 null，存档互通仅 RPG Web 系，KR 镜像/存档目录及
        // XS/CMVS/SoftPAL/Web 输入迁移分支均与 ETHORNELL 互斥，执行顺序等效。
        EnginePluginBootstrap.ensureForLaunch(context, game.engine)?.let {
            return LaunchResult.Failure.PluginBootstrapFailed(it)
        }
        // MV/MZ 存档互通开启时：登记待回写，并在同一游戏的引擎会话未运行时先同步一次
        // （补上次回写 + 本次导入）。登记与同步结果无关——即使本次同步失败/推迟，退出后仍要回写。
        if (isRpgSaveInteropEnabled(context, game)) {
            recordPendingSaveSync(context, game.uri)
            try {
                synchronized(perGameLock(game.uri)) {
                    // 同一游戏的旧会话仍在写入 savedata 时绝不复制（进程内锁约束不了独立引擎进程），
                    // 半写入文件会被当成有效存档。此时保留 pending，交给前台兜底在会话退出后同步。
                    if (isEngineSessionRunning(context, game, path)) {
                        Log.i(TAG, "rpg save interop sync deferred (session running) uri=${game.uri}")
                    } else {
                        val result = syncRpgSavesForDirectory(context, game, File(path))
                        if (result == null) {
                            // 独立存档目录不可用：跳过本轮，绝不回退游戏根目录（H4）
                            Log.i(TAG, "rpg save interop sync deferred (scoped save dir unavailable) uri=${game.uri}")
                        } else {
                            Log.i(
                                TAG,
                                "rpg save interop sync uri=${game.uri} imported=${result.imported} exported=${result.exported} " +
                                    "toTyranor=${result.toTyranor} toStandard=${result.toStandard} deleted=${result.movedToDeleted} failed=${result.failed}",
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "rpg save interop sync failed uri=${game.uri}", t)
            }
        }
        // System35 / System4 / CMVS / Ethornell / Kirikiri 宿主专属前置准备（存档目录预创建、预检、旧档导入、
        // CMVS 配置、Ethornell 资源/字体/存档准备及 KR SAF 镜像/存档目录准备）由已迁移适配器在原时点执行，
        // 保持失败类型、日志与取消语义。
        val prepared = BuiltinEngineRegistry.migrated[game.engine]?.prepareLaunch(
            context = context,
            game = game,
            path = path,
            settings = settings,
            request = BuiltinPrepareRequest(
                expectedSaveDirectoryKey = expectedSaveDirectoryKey,
                allowLegacySaveImport = allowXs4LegacyImport,
            ),
        ) ?: BuiltinPrepareResult()
        prepared.failure?.let { return it }
        val cmvsToken = prepared.dispatchToken
        // SoftPAL（sena-rs）固定写 <游戏根>/save，与存档管理共用可用性判断。
        if (game.engine == EngineType.SOFTPAL && !GameSaveManager.softpalSaveLocation(File(path)).available) {
            return LaunchResult.Failure.SenaSaveLocationUnavailable
        }
        // “总是/不再”持久化为全局补丁策略；“本次”不落盘，仅本次按 auto 生效
        if (game.engine == EngineType.ARTEMIS) {
            when (patchChoice) {
                ArtemisPatchChoice.ALWAYS ->
                    EngineSettingsStore.setArtAutoPatch(context, EngineSettingsStore.AUTO_PATCH_AUTO)
                ArtemisPatchChoice.NEVER ->
                    EngineSettingsStore.setArtAutoPatch(context, EngineSettingsStore.AUTO_PATCH_OFF)
                else -> Unit
            }
        }
        // 输入重映射：旧 __touch_pad.js 布局/预设 → 新方案文件（幂等；仅 Web 系引擎有旧数据）
        if (game.engine in WEB_INPUT_ENGINES) {
            // 取消必须原样传播（AGENTS.md 错误协议）：不用 runCatching 一把吞，
            // 否则取消会被当成迁移失败只记日志、启动继续走下去
            try {
                InputRemapRepository.migrateLegacyIfNeeded(context.applicationContext, game.uri)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "input legacy migration failed uri=${game.uri}", t)
                diagnostics?.record("INPUT_MIGRATION_FAILED", "PREPARE", DiagnosticSeverity.WARN, DiagnosticDetails.fromException(t))
            }
        }
        // 阻塞准备（镜像/overlay/PFS）完成后进入内置分发：取消检查、运行库准备、Intent 共享附加、
        // 启动前取消检查与 CMVS 回查由 BuiltinLaunchCoordinator.kt 统一按原顺序执行。
        // Artemis 的补丁/Android 设置/版本选择由适配器 buildDispatchIntent 在原构建时点执行。
        val callerContext = currentCoroutineContext()
        val resolvedInMultiWindowMode = resolveMultiWindowMode(
            context = context,
            override = callerContext[LaunchMultiWindowOverride]?.value,
        )
        var cmvsForwardOutcome: CompletableDeferred<PlayerOrientationTrampolineActivity.ForwardOutcome>? = null
        var cmvsCancelled = false
        return try {
            dispatchBuiltinLaunch(
                context = context,
                game = game,
                settings = settings,
                diagnostics = diagnostics,
                cmvsToken = cmvsToken,
                onDispatched = onDispatched,
                buildIntent = {
                    val adapter = requireNotNull(BuiltinEngineRegistry.migrated[game.engine]) {
                        "Missing built-in adapter for ${game.engine}"
                    }
                    val built = adapter.buildDispatchIntent(context, game, path, settings, patchChoice, prepared)
                    val intent = built.intent
                    if (built.failure == null && intent != null) {
                        applyPlayerPresentation(context, game, intent)
                        built.afterPresentation?.invoke(context)
                        adapter.beforeDispatch(context, game, path, settings)
                    }
                    built
                },
                startActivity = { ctx, intent ->
                    val dispatchToken = intent.getStringExtra(LaunchContract.ETHORNELL_DISPATCH_TOKEN)
                    val targetOrientation = targetOrientationOf(intent)
                    val launchIntent = if (isLiveSameGameSingleInstanceHost(ctx, intent, path)) {
                        intent
                    } else {
                        PlayerOrientationTrampolineActivity.wrapIfNeeded(
                            context = ctx,
                            targetIntent = intent,
                            targetOrientation = targetOrientation,
                            handoffToken = dispatchToken,
                            inMultiWindowMode = resolvedInMultiWindowMode,
                            outcomeToken = cmvsToken,
                        )
                    }
                    val trampolineUsed = launchIntent !== intent
                    val trampolineHandoff = trampolineUsed && dispatchToken != null
                    if (trampolineHandoff) {
                        PlayerOrientationTrampolineActivity.markPendingHandoff(dispatchToken)
                    }
                    if (cmvsToken != null && trampolineUsed) {
                        cmvsForwardOutcome = CompletableDeferred<PlayerOrientationTrampolineActivity.ForwardOutcome>().also { deferred ->
                            PlayerOrientationTrampolineActivity.registerForwardOutcomeListener(
                                cmvsToken,
                                PlayerOrientationTrampolineActivity.ForwardOutcomeListener { outcome ->
                                    deferred.complete(outcome)
                                },
                            )
                        }
                    }
                    try {
                        ctx.startActivity(launchIntent)
                    } catch (failure: Throwable) {
                        if (trampolineHandoff) {
                            PlayerOrientationTrampolineActivity.clearPendingHandoff(dispatchToken)
                        }
                        if (cmvsForwardOutcome != null && cmvsToken != null) {
                            PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(cmvsToken)
                            cmvsForwardOutcome = null
                        }
                        throw failure
                    }
                },
                awaitCmvsForwardOutcome = {
                    val deferred = cmvsForwardOutcome
                    if (deferred == null || cmvsToken == null) {
                        null
                    } else {
                        val outcome = withContext(NonCancellable) {
                            val result = try {
                                withTimeoutOrNull(CMVS_TRAMPOLINE_FORWARD_TIMEOUT_MS) {
                                    deferred.await()
                                }
                            } finally {
                                PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(cmvsToken)
                                cmvsForwardOutcome = null
                            }
                            if (result == PlayerOrientationTrampolineActivity.ForwardOutcome.FAILED && !callerContext.isActive) {
                                PlayerOrientationTrampolineActivity.notifyForwardFailed()
                            }
                            result
                        }
                        if (outcome == PlayerOrientationTrampolineActivity.ForwardOutcome.CANCELLED) {
                            cmvsCancelled = true
                        }
                        outcome
                    }
                },
                publishFailure = { failure ->
                    if (!callerContext.isActive) {
                        dispatchBackgroundLaunchFailure(failure)
                    }
                },
                classifyFailure = { error -> LaunchResult.Failure.StartFailed(error.message) },
                complete = { dispatched ->
                    if (cmvsCancelled) {
                        LaunchResult.Success
                    } else {
                        completeLaunch(context, game, dispatched)
                    }
                },
            )
        } finally {
            if (cmvsForwardOutcome != null && cmvsToken != null) {
                PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(cmvsToken)
            }
        }
    }

    /**
     * 第三方 APK 运行时模块：先刷新发现结果（缓存可能早于模块安装/卸载/更新），再把游戏文件夹
     * 绝对路径交给模块的显式组件。`Dispatched` 只代表 Intent 已交棒，不承诺游戏运行成功。
     *
     * [RuntimeModuleLaunchResult.ModuleMissing] / [ModuleDisabled] 会把游戏降级为 UNKNOWN；
     * [RuntimeModuleLaunchResult.PathUnresolved] 不请求「所有文件访问」——模块自己负责存储权限。
     */
    private suspend fun launchRuntimeModule(
        context: Context,
        game: ScanGame,
        preparedModule: RuntimeModuleDescriptor?,
        expectedSaveDirectoryKey: String?,
        onDispatched: () -> Unit,
    ): LaunchResult {
        // 发现查询失败不是「模块缺失」：直接上报通用失败，避免把全部绑定误降级。
        when (val discovery = RuntimeModuleRegistry.refresh(context)) {
            is RuntimeModuleDiscoveryResult.Failure ->
                return LaunchResult.Failure.RuntimeModuleFailed(
                    RuntimeModuleLaunchResult.StartFailed(discovery.detail),
                )

            is RuntimeModuleDiscoveryResult.Success -> Unit
        }
        // 没有包名就没有可保留的绑定，但仍把条目降级，避免 UI 提示与状态不一致。
        val packageName = game.runtimeModulePackage?.takeIf { it.isNotBlank() }
        if (packageName == null) {
            degradeRuntimeModuleGame(context, game, null)
            return LaunchResult.Failure.RuntimeModuleFailed(RuntimeModuleLaunchResult.ModuleMissing)
        }
        val module = RuntimeModuleRegistry.find(packageName)
        if (module == null) {
            degradeRuntimeModuleGame(context, game, packageName)
            return LaunchResult.Failure.RuntimeModuleFailed(RuntimeModuleLaunchResult.ModuleMissing)
        }
        if (!module.enabled) {
            degradeRuntimeModuleGame(context, game, packageName)
            return LaunchResult.Failure.RuntimeModuleFailed(RuntimeModuleLaunchResult.ModuleDisabled)
        }
        if (preparedModule == null || module != preparedModule) {
            return LaunchResult.Failure.RuntimeModuleFailed(
                RuntimeModuleLaunchResult.StartFailed("runtime module changed during launch admission"),
            )
        }
        val currentGame = GameLibraryFacade.loadGames(context).firstOrNull { it.uri == game.uri }
        if (currentGame?.engine != EngineType.RUNTIME_MODULE || currentGame.runtimeModulePackage != packageName) {
            return LaunchResult.Failure.RuntimeModuleFailed(
                RuntimeModuleLaunchResult.StartFailed("runtime module game binding changed"),
            )
        }
        if (module.saves != null) {
            val location = try {
                GameSaveManager(context).resolveRuntimeSaveLocation(game, packageName, module.saves.fingerprint)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GameSaveException) {
                return LaunchResult.Failure.SavePreparationFailed(SaveSyncError.SAVE_UNAVAILABLE)
            }
            val directory = location.directory
            if (!location.available || directory == null || expectedSaveDirectoryKey != SAVE_DIRECTORY_KEY_PREFIX + directory.canonicalPath) {
                return LaunchResult.Failure.SavePreparationFailed(SaveSyncError.SAVE_UNAVAILABLE)
            }
        }
        // 模块自己校验目录是否存在、可读，主 App 不要求「所有文件访问」。
        val path = GamePathUtils.resolveLocalPath(context, game.uri)
            ?: return LaunchResult.Failure.RuntimeModuleFailed(RuntimeModuleLaunchResult.PathUnresolved)
        val settingsPayload = try {
            module.settings?.let { spec ->
                val overrides = PerGameSettingsStore.getRuntimeModuleSettings(context, game.uri, packageName)
                spec.encode(spec.resolve(overrides)) ?: return LaunchResult.Failure.RuntimeModuleFailed(
                    RuntimeModuleLaunchResult.StartFailed("invalid runtime module settings payload"),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return LaunchResult.Failure.RuntimeModuleFailed(RuntimeModuleLaunchResult.StartFailed(failure.message))
        }
        currentCoroutineContext().ensureActive()
        return when (val result = RuntimeModuleLauncher.launch(context, module, game, path, settingsPayload)) {
            RuntimeModuleLaunchResult.Dispatched -> completeLaunch(context, game, onDispatched)

            RuntimeModuleLaunchResult.ModuleMissing,
            RuntimeModuleLaunchResult.ModuleDisabled,
            RuntimeModuleLaunchResult.EntryMissing -> {
                degradeRuntimeModuleGame(context, game, packageName)
                LaunchResult.Failure.RuntimeModuleFailed(result)
            }

            else -> LaunchResult.Failure.RuntimeModuleFailed(result)
        }
    }

    /** 模块缺失/禁用后的绑定清理；清理失败只记日志，不改变本次启动失败的既定结果。 */
    private fun degradeRuntimeModuleGame(context: Context, game: ScanGame, expectedPackage: String?) {
        try {
            RuntimeModuleBindings.degradeGame(context, game.uri, expectedPackage)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Log.w(TAG, "degrade runtime module game failed uri=${game.uri}", t)
        }
    }

    /**
     * Artemis 补丁确认弹窗的触发条件：补丁策略为“启动时询问”（单游戏覆盖 > 全局）
     * 且该游戏确实需要 PFS 基础补丁（缺 system.ini 且存在 .pfs）。
     * UI 层据此弹窗，用户选择经 [launch] 的 [patchChoice] 传入。
     * 含 runBlocking 的设置读取与目录枚举，切 IO 执行。
     */
    suspend fun needsArtemisPatchConfirm(context: Context, game: ScanGame): Boolean =
        withContext(Dispatchers.IO) {
            if (game.engine != EngineType.ARTEMIS) return@withContext false
            // 单游戏覆盖值走白名单校验：损坏/历史遗留的非法值回退全局，防止静默改变补丁行为
            val settings = EngineSettingsResolver.resolve(context, game, null)
            // 自研内核不做 PFS/system.ini 补丁，无需询问
            if (settings.artKernel == EngineSettingsStore.ART_KERNEL_CLEAN) return@withContext false
            val strategy = settings.artAutoPatch
            if (strategy != EngineSettingsStore.AUTO_PATCH_ASK) return@withContext false
            val path = resolveGameDirectory(context, game) ?: return@withContext false
            ArtemisPfsUnpacker.needsBasePatch(path)
        }

    /**
     * RPG Maker MV/MZ 存档格式确认弹窗的触发条件：**引擎生效的存档目录**（独立存档开启时为
     * 外部目录，否则 `<游戏根>/savedata`，另兼容历史 `Savedata/`）内存在标准格式存档时，
     * 返回检测结果供弹窗展示；无待转化项或目录不可用返回 null。
     * 含目录枚举的 IO，切 IO 执行。
     */
    suspend fun rpgSaveFormatPending(context: Context, game: ScanGame): RpgSaveFormat.Detection? =
        withContext(Dispatchers.IO) {
            // 仅 MV/MZ 需要检测/转化；其他引擎（含手动安卓游戏）直接短路，避免无意义的目录解析
            if (!RpgSaveFormat.isRpgWebEngine(game.engine)) return@withContext null
            val root = resolveGameDirectory(context, game) ?: return@withContext null
            val dirs = effectiveRpgSaveScanDirs(context, game, root) ?: return@withContext null
            RpgSaveFormat.detectInDirs(dirs, game.engine).takeIf { it.convertibleCount > 0 }
        }

    /**
     * 手动同步/转化入口的类型化结果（PR 审查：手动入口必须感知会话状态）。
     * [Busy] 表示同一游戏的引擎会话仍在运行或启动流程正在进行——此时**未触碰任何存档**，
     * UI 应提示用户先退出游戏；[SaveDirUnavailable] 表示独立存档目录不可用。
     */
    sealed interface RpgSaveOpResult<out T> {
        /** 操作已完成，携带底层结果。 */
        data class Done<T>(val value: T) : RpgSaveOpResult<T>

        /** 同一游戏引擎会话运行中/启动中：拒绝操作且不修改存档。 */
        data object Busy : RpgSaveOpResult<Nothing>

        /** 生效存档目录不可用（独立存档开启但外部存储未挂载）。 */
        data object SaveDirUnavailable : RpgSaveOpResult<Nothing>
    }

    /**
     * 按 game.uri 的互斥协调：手动同步/转化、启动前同步、前台回写共用同一把锁，
     * 保证「忙碌判定 + 存档操作」整体原子，杜绝与运行中引擎写入交错的窗口。
     * 锁序恒为 perGameLock → INTEROP_LOCK（[RpgSaveSync] 内部），无死锁环。
     */
    private val perGameLocks = ConcurrentHashMap<String, Any>()

    // 不做淘汰（审查跟进 #3）：锁对象被占用时移除会导致同一 URI 出现两把锁、互斥失效；
    // 条目数以游戏库规模为上界（每条仅一个空对象引用），内存代价可忽略，常驻换取正确性。

    private fun perGameLock(gameUri: String): Any = perGameLocks.computeIfAbsent(gameUri) { Any() }

    /** 该游戏当前是否忙碌（引擎会话运行中或启动流程进行中）；忙碌时禁止一切存档修改。 */
    private fun isRpgGameBusy(context: Context, game: ScanGame, gameDirPath: String?): Boolean =
        launchingUris.contains(game.uri) || isEngineSessionRunning(context, game, gameDirPath)

    /**
     * 执行 MV/MZ 存档格式转化（标准 → Tyranor），输出到引擎生效存档目录。
     * 会话忙碌时返回 [RpgSaveOpResult.Busy] 且不修改任何存档。
     * @throws GameSaveException 游戏目录不可用时抛出（类型化错误码）。
     */
    suspend fun convertRpgSaveFormat(context: Context, game: ScanGame): RpgSaveOpResult<RpgSaveFormat.ConvertResult> =
        withContext(Dispatchers.IO) {
            val root = resolveGameDirectory(context, game)?.let(::File)
                ?: throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED, detail = game.uri)
            synchronized(perGameLock(game.uri)) {
                if (isRpgGameBusy(context, game, root.absolutePath)) {
                    return@synchronized RpgSaveOpResult.Busy
                }
                val dirs = effectiveRpgSaveScanDirs(context, game, root.absolutePath)
                    ?: return@synchronized RpgSaveOpResult.SaveDirUnavailable
                // 转化会移动标准侧源文件并写生效目录，由 convert 内部自持 INTEROP_LOCK（可重入），
                // 与外层 perGameLock 构成 perGameLock → INTEROP_LOCK（与同步一致，无死锁环）。
                RpgSaveOpResult.Done(
                    RpgSaveFormatConverter.convert(outputDir = dirs.first(), sourceDirs = dirs, engine = game.engine),
                )
            }
        }

    /**
     * MV/MZ 检测/转化的目录组：首选引擎生效存档目录（独立存档开关决定，与同步侧一致，
     * GameSaveManager.resolveSaveLocation 同源），并附加兼容扫描目录：
     * - 非独立存档：历史 `Savedata/`；
     * - 独立存档：游戏根 `savedata/` + `Savedata/`（用户从非独立切到独立后，旧标准档
     *   仍能被检测/转化进生效目录——引擎只读外部目录，转化是唯一的迁移通道）。
     * 独立存档开启但外部目录不可用（存储未挂载）时返回 null——绝不能把游戏根当生效目录：
     * 引擎根本不读那里，转化会写进永远不被读取的位置（PR 审查 B1）。
     */
    private fun effectiveRpgSaveScanDirs(context: Context, game: ScanGame, rootPath: String): List<File>? {
        if (!RpgSaveFormat.isRpgWebEngine(game.engine)) return null
        val settings = EngineSettingsResolver.resolve(context, game, rootPath)
        val effective = GameSaveManager(context).effectiveTyranoFamilySaveDirectory(
            game.uri,
            rootPath,
            settings.webScopedSaveDir,
        ) ?: return null
        return buildRpgSaveScanDirs(rootPath, effective, settings.webScopedSaveDir)
    }

    /**
     * 组装检测/转化目录组（纯函数，供单测直接校验）：**首个元素是引擎生效目录 = 转化输出落点**，
     * 其余元素仅供扫描。包含三类：
     * - 兼容目录：非独立存档的历史 `Savedata/`；独立存档时另含游戏根 `savedata/`（用户从非独立
     *   切到独立后，旧标准档仍能被检测/转化进生效目录——引擎只读外部目录）；
     * - 标准侧（JoiPlay/PC）目录：`<内容根>/save`（MV 常见 `<游戏根>/www/save`，MZ 无 www 时为
     *   `<游戏根>/save`），兼容 `Save/` 拼写。标准格式存档实际就放在这里，不纳入扫描范围就
     *   永远检测不到，转化形同不生效。
     */
    internal fun buildRpgSaveScanDirs(rootPath: String, effectiveDir: File, scoped: Boolean): List<File> {
        val compatible = if (scoped) {
            listOf(File(rootPath, "savedata"), File(rootPath, "Savedata"))
        } else {
            listOf(File(rootPath, "Savedata"))
        }
        val standard = RpgSaveFormat.standardSaveDirectories(File(rootPath))
        val seen = mutableSetOf<String>()
        return (listOf(effectiveDir) + compatible + standard).filter { dir ->
            // 与 RpgSaveFormat 共用同一去重规则：此前此处无条件小写归一，
            // 会把区分大小写文件系统上的 `Savedata/`（历史兼容目录）误判为与生效目录
            // `savedata/` 相同而丢弃，只放在 Savedata/ 的旧存档因此漏检、漏转化。
            seen.add(RpgSaveFormat.saveDirDedupKey(dir))
        }
    }

    /**
     * MV/MZ 存档互通生效值：单游戏覆盖 > 全局（经 [EngineSettingsResolver] 统一合并，M3），
     * 非 RPG 引擎恒 false。读取单游戏覆盖会命中 DB，故挂起并在 IO 线程执行，
     * 避免 UI 主线程协程被阻塞。
     */
    suspend fun isRpgSaveInteropEnabled(context: Context, game: ScanGame): Boolean {
        if (!RpgSaveFormat.isRpgWebEngine(game.engine)) return false
        return withContext(Dispatchers.IO) {
            EngineSettingsResolver.resolve(context, game, null).rpgSaveInterop
        }
    }

    /**
     * 执行一次 MV/MZ 存档互通双向同步（标准侧 `<内容根>/save` ⇄ Tyranor 侧有效存档目录）。
     * 手动入口：会话忙碌时返回 [RpgSaveOpResult.Busy] 且不修改任何存档；非 RPG 引擎返回空结果。
     * 含文件 IO，切 IO 执行。
     */
    suspend fun syncRpgSaves(context: Context, game: ScanGame): RpgSaveOpResult<RpgSaveSync.Result> =
        withContext(Dispatchers.IO) {
            if (!RpgSaveFormat.isRpgWebEngine(game.engine)) {
                return@withContext RpgSaveOpResult.Done(RpgSaveSync.Result())
            }
            val gameDir = resolveGameDirectory(context, game)?.let(::File)
                ?: throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED, detail = game.uri)
            synchronized(perGameLock(game.uri)) {
                if (isRpgGameBusy(context, game, gameDir.absolutePath)) {
                    return@synchronized RpgSaveOpResult.Busy
                }
                when (val result = syncRpgSavesForDirectory(context, game, gameDir)) {
                    null -> RpgSaveOpResult.SaveDirUnavailable
                    else -> RpgSaveOpResult.Done(result)
                }
            }
        }

    /**
     * 同步核心（供启动/前台兜底/手动入口共用）。
     * 返回 null = Tyranor 侧生效存档目录不可用（独立存档开启但外部存储未挂载）——此时
     * **跳过本轮同步**，绝不回退游戏根目录：回退会把空目录当 Tyranor 侧，清单里
     * tyranorExists 的槽位全部误走「已删除」分支，标准侧存档被错误隔离（PR 审查 H4）。
     * 上一轮调用方应保留 pending，待目录恢复后重试。
     */
    private fun syncRpgSavesForDirectory(
        context: Context,
        game: ScanGame,
        gameDir: File,
    ): RpgSaveSync.Result? {
        val settings = EngineSettingsResolver.resolve(context, game, gameDir.absolutePath)
        val tyranorDir = GameSaveManager(context).effectiveTyranoFamilySaveDirectory(
            game.uri,
            gameDir.absolutePath,
            settings.webScopedSaveDir,
        ) ?: return null
        // 标准侧兼容 save / Save 两种拼写；首选写入目录为已存在的小写 save（默认）
        val standardDirs = RpgSaveFormat.standardSaveDirectories(gameDir)
        val state = RpgSaveSyncState.forContext(context)
        return RpgSaveSync.syncWithManualSelection(
            standardDirs = standardDirs,
            tyranorDir = tyranorDir,
            engine = game.engine,
            stateStore = state,
            gameKey = game.uri,
        )
    }

    /** 记录待回写的游戏（应用回到前台时对已退出会话补一次同步）；写入失败如实记日志。 */
    fun recordPendingSaveSync(context: Context, gameUri: String) {
        if (gameUri.isBlank()) return
        if (!RpgSavePendingStore.add(context, gameUri)) {
            Log.w(TAG, "record pending save sync failed uri=$gameUri")
        }
    }

    /**
     * 应用回到前台时调用：对每个待回写游戏，等待其引擎会话进程退出后补一次同步并清除记录。
     *
     * 引擎 finish 后约 500ms 才 killProcess（且强杀无回调），回到前台时进程往往仍在，
     * 因此这里按 [SESSION_EXIT_POLL_MS] 轮询等待其退出（上限 [SESSION_EXIT_MAX_ATTEMPTS] 次）；
     * 超时仍存活视为「后台会话」本次不回写，避免与运行中的引擎并发读写。正常 finish 场景下
     * registry 在 onDestroy 已清空、判定立即通过——此时引擎已结束交互、不再写存档，
     * 立即同步是安全的；轮询真正覆盖的是「后台会话仍运行」的场景。
     *
     * 只有「确认游戏已从库中删除」「不再是 RPG 引擎」「互通开关已关闭」或「本次同步完全成功
     * （failed == 0）」才移除 pending；临时性失败（游戏库读取异常、SAF 权限失效、存储未挂载
     * 导致目录解析失败、逐槽失败、清单损坏/提交失败、目录不可用）一律保留记录，留待下次前台重试。
     */
    suspend fun flushPendingSaveSync(context: Context): Int = withContext(Dispatchers.IO) {
        val pending = RpgSavePendingStore.all(context)
        if (pending.isEmpty()) return@withContext 0
        // 一次性读取游戏库快照：逐个 pending 重复全量读取是 O(N×库)（审查 L6）
        val games = try {
            GameLibraryFacade.loadGames(context)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "rpg save interop flush: loadGames failed, keep all pending", t)
            return@withContext 0
        }
        val gamesByUri = games.associateBy { it.uri }
        var synced = 0
        pending.forEach { gameUri ->
            val game = gamesByUri[gameUri]
            if (game == null || !RpgSaveFormat.isRpgWebEngine(game.engine)) {
                // 已确认游戏不存在或非 RPG 引擎：记录无意义，移除
                RpgSavePendingStore.remove(context, gameUri)
                return@forEach
            }
            // 开关关闭后不再回写（也可能是本次登记后用户关掉了互通）
            if (!isRpgSaveInteropEnabled(context, game)) {
                RpgSavePendingStore.remove(context, gameUri)
                return@forEach
            }
            // 目录暂时解析不到（SAF 权限失效/存储未挂载/IO 异常）：保留记录待下次重试
            val gameDir = try {
                resolveGameDirectory(context, game)?.let(::File)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "rpg save interop flush: resolve dir failed, keep pending uri=$gameUri", t)
                return@forEach
            }
            if (gameDir == null) {
                Log.i(TAG, "rpg save interop flush: game dir unavailable, keep pending uri=$gameUri")
                return@forEach
            }
            val gameDirPath = gameDir.absolutePath
            var attempts = 0
            while (isEngineSessionRunning(context, game, gameDirPath) && attempts < SESSION_EXIT_MAX_ATTEMPTS) {
                delay(SESSION_EXIT_POLL_MS)
                attempts++
            }
            if (isEngineSessionRunning(context, game, gameDirPath)) return@forEach
            try {
                // 与启动前同步、手动同步/转化共用同一把 per-URI 锁：忙碌判定 + 同步整体原子
                synchronized(perGameLock(gameUri)) {
                    if (isRpgGameBusy(context, game, gameDirPath)) {
                        // 该游戏的引擎会话仍在/启动流程正在进行：保留 pending，由启动流程的同步覆盖本次
                        Log.i(TAG, "rpg save interop flush deferred (busy), keep pending uri=$gameUri")
                        return@synchronized
                    }
                    val result = syncRpgSavesForDirectory(context, game, gameDir)
                    when {
                        // 目录不可用：本轮跳过，保留 pending（绝不套用删除语义，H4）
                        result == null ->
                            Log.i(TAG, "rpg save interop flush deferred (scoped save dir unavailable), keep pending uri=$gameUri")
                        // 同步有失败项：如实保留 pending，下次前台重试（H1——failed 也可能来自
                        // 清单损坏/提交失败，直接移除会让刚玩完的回写永久丢失）
                        result.failed > 0 ->
                            Log.w(TAG, "rpg save interop flush incomplete (failed=${result.failed}), keep pending uri=$gameUri")
                        else -> {
                            synced++
                            RpgSavePendingStore.remove(context, gameUri)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // 同步抛错保留 pending，下次前台重试
                Log.w(TAG, "rpg save interop flush failed, keep pending uri=$gameUri", t)
            }
        }
        synced
    }

    /**
     * 对应 host 进程是否正运行**同一游戏**的会话。仅按进程后缀判断会把「任意后台
     * Tyrano 游戏」误判为本游戏在跑，导致本游戏的回写被永久跳过；故先看
     * [EngineSessionRegistry] 登记的当前游戏目录是否与本游戏一致，再用进程存活兜底
     * （登记在宿主被强杀时可能残留，进程不在了就不算运行）。
     */
    private fun isEngineSessionRunning(context: Context, game: ScanGame, gameDirPath: String?): Boolean {
        if (gameDirPath.isNullOrBlank()) return false
        val hosts = if (game.engine == EngineType.RPG_MV || game.engine == EngineType.RPG_MZ) {
            // v1/v2 跑在 :rpgmaker，v0 跑在 :tyrano；两者任一在跑同一游戏都视为运行中
            listOf(EngineSessionRegistry.HOST_RPGMAKER to ":rpgmaker", EngineSessionRegistry.HOST_TYRANO to ":tyrano")
        } else {
            listOf(EngineSessionRegistry.HOST_TYRANO to ":tyrano")
        }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val running = am.runningAppProcesses.orEmpty()
        return hosts.any { (host, suffix) ->
            if (running.none { proc -> proc.processName.endsWith(suffix) }) return@any false
            val registered = EngineSessionRegistry.currentGame(context, host) ?: return@any false
            samePath(registered, gameDirPath)
        }
    }

    /** 目录等价判定：优先 canonicalPath，失败退回字符串比较。 */
    private fun samePath(a: String, b: String): Boolean = try {
        File(a).canonicalPath == File(b).canonicalPath
    } catch (_: Throwable) {
        a == b
    }

    private fun targetOrientationOf(intent: Intent): Int =
        intent.getIntExtra(LaunchContract.ORIENTATION, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)

    /**
     * 对全部内置 `singleInstance` 宿主判定是否应跳过方向蹦床、直接透传原 Intent，避免与旧会话锁定的方向
     * 冲突引发 180° 二次翻转：
     * - 仅 [TyranoActivity] 与 [RpgMakerActivity] 支持 `onNewIntent` 热切不同游戏：通过
     *   [EngineSessionRegistry.currentLiveGame] 校验当前运行游戏与目标游戏一致，且 `appTasks` 中存在活跃
     *   任务时才跳过蹦床（注：同一游戏修改设置后回传 `onNewIntent` 触发 `recreate()` 属极低频边界，
     *   此时沿用跳过蹦床策略，不再额外预旋转）；
     * - 其余内置 `singleInstance` 宿主在已有存活实例时都会拒绝热切游戏并直接回到原会话，因此只要目标宿主
     *   进程存活（`runningAppProcesses` 同 UID 精确匹配）且 `appTasks` 中存在对应活跃任务，即可跳过蹦床。
     */
    private fun isLiveSameGameSingleInstanceHost(
        context: Context,
        targetIntent: Intent,
        gameDirPath: String,
    ): Boolean {
        val targetClassName = targetIntent.component?.className ?: return false
        val sessionHost = when (targetClassName) {
            TyranoActivity::class.java.name -> EngineSessionRegistry.HOST_TYRANO
            RpgMakerActivity::class.java.name -> EngineSessionRegistry.HOST_RPGMAKER
            else -> null
        }
        if (sessionHost != null) {
            val liveGame = EngineSessionRegistry.currentLiveGame(context, sessionHost) ?: return false
            if (!samePath(liveGame, gameDirPath)) return false
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            return hasActiveHostTask(manager, context.packageName, targetClassName)
        }
        return hasLiveSingleInstanceHostTask(context, targetClassName)
    }

    private fun hasLiveSingleInstanceHostTask(
        context: Context,
        targetClassName: String,
    ): Boolean {
        val processSuffix = SINGLE_INSTANCE_HOST_PROCESSES[targetClassName] ?: return false
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val expectedProcess = "${context.packageName}$processSuffix"
        val hostAlive = runCatching {
            manager.runningAppProcesses.orEmpty().any {
                it.uid == Process.myUid() && it.processName == expectedProcess
            }
        }.getOrDefault(false)
        if (!hostAlive) return false
        return hasActiveHostTask(manager, context.packageName, targetClassName)
    }

    private fun hasActiveHostTask(
        manager: ActivityManager,
        packageName: String,
        targetClassName: String,
    ): Boolean = runCatching {
        manager.appTasks.orEmpty().any { candidate ->
            val info = runCatching { candidate.taskInfo }.getOrNull() ?: return@any false
            if (info.numActivities <= 0) return@any false
            val baseComponent = info.baseIntent.component
            info.baseActivity?.className == targetClassName ||
                (baseComponent?.packageName == packageName && baseComponent.className == targetClassName)
        }
    }.getOrDefault(false)

    /**
     * Native engines receive a real /storage path, so SAF tree grants are not enough on Android 11+.
     * Match RinneMobile's requirement: ask the user to enable "Manage all files" before launching.
     */
    private fun requestAllFilesAccessIfNeeded(context: Context, game: ScanGame, path: String): LaunchResult.Failure? {
        if (!AllFilesAccess.isMissing()) return null
        // A persisted SAF tree grant is sufficient for the mirror itself. Direct
        // directory/MediaStore supplementation remains best-effort on restricted ROMs.
        if (game.engine == EngineType.KIRIKIRI && GamePathUtils.isRemovableStoragePath(path)) return null
        if (!needsAllFilesAccess(path)) return null

        return if (AllFilesAccess.openSettings(context)) {
            LaunchResult.Failure.AllFilesAccessRequested
        } else {
            LaunchResult.Failure.AllFilesAccessMissing
        }
    }

    private fun requestGameStorageAccess(context: Context, game: ScanGame, path: String?): LaunchResult.Failure? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 权限撤销时 isDirectory 可能失败。此处仅用系统映射请求权限，绝不把回退路径交给宿主。
            val candidate = storagePermissionCandidate(game.engine, path) { GamePathUtils.safUriToPath(game.uri) }
            return candidate?.let { requestAllFilesAccessIfNeeded(context, game, it) }
        }
        if (path == null && game.engine == EngineType.ETHORNELL) return null
        // File.isDirectory 和 MediaStore 查询都可能因缺少旧版存储权限而失败。
        val candidate = path ?: GamePathUtils.safUriToPath(game.uri)
        if (candidate == null) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                !GamePathUtils.isMediaStoreDownload(game.uri)
            ) return null
        } else {
            if (!needsAllFilesAccess(candidate)) return null
            if (game.engine == EngineType.KIRIKIRI && GamePathUtils.isRemovableStoragePath(candidate)) return null
            val directory = File(candidate)
            if (directory.isDirectory && directory.canRead() && directory.canWrite()) return null
        }
        return requestLegacyStorageAccess(context)
    }

    /** Resuming a verified live player must not re-enter save recovery or start a second Activity. */
    private suspend fun restoreSystemNnn(context: Context, game: ScanGame): LaunchResult? {
        return try {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val root = SystemNnnGameDirectory.committed(context, game.uri) ?: SystemNnnGameDirectory.resolve(game.uri)
            if (root?.let(SystemNnnCopyStore::resourcesEvicted) == true) return null
            val player = android.content.ComponentName(context.packageName, "com.tyranor.runtime.systemnnn.PlayerActivity")
            val task = manager.appTasks.firstOrNull { candidate ->
                val info = candidate.taskInfo ?: return@firstOrNull false
                val base = info.baseIntent
                val baseUri = base.getStringExtra(LaunchContract.ROOT_URI)
                @Suppress("DEPRECATION")
                val id = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.taskId else info.id
                id >= 0 && info.numActivities > 0 &&
                    ((base.component == player && (baseUri == null || baseUri == game.uri)) || info.topActivity == player) &&
                    SystemNnnHost.isLivePlayerTask(context, id, game.uri, root)
            } ?: return null
            currentCoroutineContext().ensureActive()
            task.moveToFront()
            completeLaunch(context, game) {}
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(TAG, "Could not restore the SystemNNN task; attempting a new launch", failure)
            null
        }
    }

    /**
     * SystemNNN opens the game directory in place. A directory that the engine cannot read or write
     * is reported as a typed failure; the app never copies the game elsewhere.
     *
     * Copies committed by older builds stay readable so their saves are not stranded, but they are
     * never created or rehydrated anymore.
     */
    private suspend fun prepareSystemNnnResources(
        context: Context,
        game: ScanGame,
    ): LaunchResult.Failure? {
        fun failed(error: SystemNnnResourceError) = LaunchResult.Failure.SystemNnnResourcesFailed(error)
        try {
            val copy = SystemNnnGameDirectory.committed(context, game.uri)
            if (copy != null) {
                // Legacy copy from a build that still created them; direct access is not required.
                if (!SystemNnnCopyStore.readableBootstrap(copy)) return failed(SystemNnnResourceError.CORRUPT_COPY)
                return if (systemNnnSavesWritable(context, copy)) null else failed(SystemNnnResourceError.SAVE_NOT_WRITABLE)
            }
            val path = SystemNnnGameDirectory.resolve(game.uri) ?: return LaunchResult.Failure.GameDirUnresolved
            requestSystemNnnStorage(context, game, path.absolutePath)?.let { return it }
            val root = SystemNnnGameDirectory.accessible(game.uri, path) ?: return failed(when {
                Files.notExists(path.toPath()) -> SystemNnnResourceError.SOURCE_MISSING
                Files.isRegularFile(path.toPath()) -> SystemNnnResourceError.INVALID_SOURCE
                else -> SystemNnnResourceError.STORAGE_RESTRICTED
            })
            if (!SystemNnnCopyStore.readableBootstrap(root)) return failed(SystemNnnResourceError.INVALID_SOURCE)
            return if (systemNnnSavesWritable(context, root)) null else failed(SystemNnnResourceError.SAVE_NOT_WRITABLE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SaveSyncException) {
            return LaunchResult.Failure.SavePreparationFailed(failure.code)
        } catch (failure: SystemNnnCopyStore.Failure) {
            return failed(when (failure.reason) {
                SystemNnnCopyStore.Reason.SOURCE_MISSING -> SystemNnnResourceError.SOURCE_MISSING
                SystemNnnCopyStore.Reason.INVALID_SOURCE -> SystemNnnResourceError.INVALID_SOURCE
                SystemNnnCopyStore.Reason.BUSY -> SystemNnnResourceError.SOURCE_BUSY
                SystemNnnCopyStore.Reason.CORRUPT_COPY -> SystemNnnResourceError.CORRUPT_COPY
                SystemNnnCopyStore.Reason.NO_GRANT,
                SystemNnnCopyStore.Reason.COPY_FAILED,
                -> SystemNnnResourceError.STORAGE_RESTRICTED
            })
        } catch (_: IOException) {
            return failed(SystemNnnResourceError.STORAGE_RESTRICTED)
        } catch (_: SecurityException) {
            return failed(SystemNnnResourceError.STORAGE_RESTRICTED)
        }
    }

    private fun systemNnnSavesWritable(context: Context, root: File): Boolean = try {
        val saves = SystemNnnHost.saveDirectory(context, root)
        (if (saves.exists()) saves else root).canWrite()
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun requestSystemNnnStorage(context: Context, game: ScanGame, path: String): LaunchResult.Failure? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return requestAllFilesAccessIfNeeded(context, game, path)
        if (!needsAllFilesAccess(path) && !path.startsWith("/storage/")) return null
        return requestLegacyStorageAccess(context)
    }

    private fun requestLegacyStorageAccess(context: Context): LaunchResult.Failure? {
        val app = context.applicationContext
        if (app.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        ) return null
        val opened = runCatching {
            app.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
        return if (opened) LaunchResult.Failure.StorageAccessRequested else LaunchResult.Failure.StorageAccessMissing
    }

    private fun recoverSystemNnnSaves(context: Context, game: ScanGame): LaunchResult.Failure? {
        if (game.engine != EngineType.SYSTEMNNN) return null
        return try {
            GameSaveManager(context).recoverSystemNnnSavesForLaunch(game)
            null
        } catch (failure: GameSaveException) {
            LaunchResult.Failure.SavePreparationFailed(
                if (failure.code == SaveErrorCode.ENGINE_RUNNING) SaveSyncError.GAME_RUNNING else SaveSyncError.SAVE_UNAVAILABLE,
            )
        }
    }

    /** 判断路径是否位于共享存储（原生引擎无法仅凭 SAF 授权读取），供启动前与手动添加目录共用。 */
    internal fun needsAllFilesAccess(path: String): Boolean {
        val normalized = path.replace('\\', '/')
        val primaryRoot = PrimaryStorageRoot.get()
        return normalized == "/sdcard" ||
            normalized.startsWith("/sdcard/") ||
            normalized == primaryRoot ||
            normalized.startsWith("$primaryRoot/") ||
            GamePathUtils.isRemovableStoragePath(normalized)
    }

    internal fun applyPlayerPresentation(context: Context, game: ScanGame, intent: Intent) {
        if (!intent.hasExtra(LaunchContract.GRAPHICS_FILTER_CHAIN)) intent.putDisabledGraphicsRequest()
        intent.putExtra(LaunchContract.ORIENTATION, LaunchOrientationMonitor.resolvePlayerOrientation(context))
        intent.putExtra(LaunchContract.UI_LANGUAGE_TAG, AppLocaleController.engineUiLanguageTag(context))
        intent.putExtra(LaunchContract.GAMES_TITLE, game.title)
        game.coverUri?.let { intent.putExtra(LaunchContract.GAME_COVER_URI, it) }
        intent.putExtra(LaunchContract.STARTUP_APP_ICON, AppIconSwitcher.iconResource(context))
        // 注入 App 统一主题色与深浅色：引擎壳自绘 UI（确认/输入弹窗按钮等）经
        // EngineThemeColors.fromIntent / KrDialogStyle 读取，缺失时回落默认绿。
        // 主题色来自 ui 层写入的纯数据快照（ThemeColorPayloadStore），core 不反向依赖 theme。
        val theme = ThemeColorPayloadStore.current ?: ThemeColorPayload.DEFAULT
        intent.putExtra(LaunchContract.DARK_MODE, theme.darkMode)
        intent.putExtra(LaunchContract.PRIMARY_COLOR, theme.primaryArgb)
        intent.putExtra(LaunchContract.THEME_COLOR_PRIMARY, theme.primaryArgb)
        intent.putExtra(LaunchContract.THEME_COLOR_ON_PRIMARY, theme.onPrimaryArgb)
        intent.putExtra(LaunchContract.THEME_COLOR_CARD, theme.cardArgb)
        intent.putExtra(LaunchContract.THEME_COLOR_TEXT, theme.textArgb)
        intent.putExtra(LaunchContract.THEME_COLOR_TEXT_MUTED, theme.mutedArgb)
    }

    /**
     * 手动添加的安卓游戏：按 `launchTarget` 承载的包名取启动 Intent 直接跳转；
     * 未安装 / 无启动入口 / 启动入口失效 → [LaunchResult.Failure.AndroidAppMissing]。
     * 与内置引擎路径同语义：启动前确认未取消，取消原样传播；最近记录失败不影响启动结果。
     */
    private suspend fun launchAndroidApp(context: Context, game: ScanGame): LaunchResult {
        val packageName = AndroidAppGames.packageNameOf(game)
            ?: return LaunchResult.Failure.AndroidAppMissing
        // PackageManager 查询本身也可能抛 binder 异常，统一折叠为「应用不可用」
        val intent = runCatching { context.packageManager.getLaunchIntentForPackage(packageName) }
            .getOrNull()
            ?: return LaunchResult.Failure.AndroidAppMissing
        return try {
            currentCoroutineContext().ensureActive()
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.putDisabledGraphicsRequest()
            context.startActivity(intent)
            // 应用已拉起即成功；最近记录写失败不改变启动结果（独立兜底）
            runCatching { GameLibraryFacade.recordRecentGame(context, game) }
                .onFailure { Log.w(TAG, "record recent android app failed uri=${game.uri}", it) }
            LaunchResult.Success
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ActivityNotFoundException) {
            // 解析后应用被卸载/入口被移除的竞态
            LaunchResult.Failure.AndroidAppMissing
        } catch (e: SecurityException) {
            // 应用被禁用等可见性变化
            LaunchResult.Failure.AndroidAppMissing
        } catch (e: Exception) {
            LaunchResult.Failure.StartFailed(e.message)
        }
    }

    /**
     * Windows 游戏（CatSystem2）经外置 Winlator 启动：解析游戏目录真实路径 →
     * 解析主 exe（`launchFile` 优先）→ 交给 Winlator 挂载目录（自动空闲盘符）并按相对文件名启动。
     * 合并全局和单游戏参数后交给 Winlator。
     *
     * YU-RIS 不会到这里：它已有外置 APK 模块，在调用方的
     * `ExternalEngineModuleRegistry.isExternalEngine` 分流处就被排除。
     */
    private suspend fun launchWindowsViaWinlator(
        context: Context,
        game: ScanGame,
        target: ExternalEmulatorTarget,
        onDispatched: () -> Unit,
    ): LaunchResult {
        val path = resolveGameDirectory(context, game)
        requestGameStorageAccess(context, game, path)?.let { return it }
        if (path == null) return LaunchResult.Failure.GameDirUnresolved
        val exeName = YurisLaunchFiles.resolveExeName(game, path)
            ?: return LaunchResult.Failure.YurisExeMissing
        currentCoroutineContext().ensureActive()
        val winlator = EngineSettingsResolver.resolve(context, game, path).winlator
        val result = ExternalEmulatorLauncher.launchWinlator(
            context = context,
            target = target,
            dirPath = path,
            exeName = exeName,
            launchId = game.uri,
            options = WinlatorContract.LaunchOptions(
                containerId = winlator.containerId,
                containerName = winlator.containerName,
                graphicsDriver = winlator.graphicsDriver,
                dxwrapper = winlator.dxwrapper,
                screenSize = winlator.screenSize,
                lcAll = winlator.lcAll,
                tz = winlator.tz,
                box64Preset = winlator.box64Preset,
                save = winlator.save,
            ),
        )
        if (result.success) {
            return completeLaunch(context, game, onDispatched)
        }
        return LaunchResult.Failure.ExternalEmulatorFailed(result)
    }

    /** Restore a live task without re-reading changed settings/resources or sending a new game payload. */
    private fun restoreEthornell(context: Context, game: ScanGame): LaunchResult {
        return try {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val task = manager?.appTasks?.firstOrNull { candidate ->
                val base = candidate.taskInfo?.baseIntent ?: return@firstOrNull false
                base.component?.packageName == context.packageName &&
                    base.component?.className == "com.core.ethornell.EthornellActivity" &&
                    base.getStringExtra(LaunchContract.ROOT_URI) == game.uri
            } ?: return LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.SESSION_BUSY)
            // moveToFront cannot create a new Activity or deliver a mismatched onNewIntent payload.
            task.moveToFront()
            runCatching { GameLibraryFacade.recordRecentGame(context, game) }
            LaunchResult.Success
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LaunchResult.Failure.StartFailed(error.message)
        }
    }

    internal suspend fun auditXs4(context: Context, game: ScanGame): LaunchResult = withLaunchDiagnostics(EngineType.XSYS4, "AIN_AUDIT") { diagnostics ->
        require(game.engine == EngineType.XSYS4)
        val path = resolveGameDirectory(context, game)
        requestGameStorageAccess(context, game, path)?.let { return@withLaunchDiagnostics it }
        if (path == null) return@withLaunchDiagnostics LaunchResult.Failure.GameDirUnresolved
        if (Xs4Entry.resolve(File(path), game.launchFile) == null) {
            return@withLaunchDiagnostics LaunchResult.Failure.Xs4IniMissing
        }
        val pack = NativeRuntimePack.PACK_XSYSTEM
        if (!NativeRuntimePack.ensure(context.applicationContext, pack)) {
            return@withLaunchDiagnostics LaunchResult.Failure.EngineLibraryPackFailed(pack)
        }
        val settings = EngineSettingsResolver.resolve(context, game, path)
        val intent = Intent(context, Xs4AuditActivity::class.java).apply {
            diagnostics.attach(this)
            putXs4LaunchOptions(path, game, settings)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        applyPlayerPresentation(context, game, intent)
        currentCoroutineContext().ensureActive()
        try {
            val targetOrientation = targetOrientationOf(intent)
            val launchIntent = if (hasLiveSingleInstanceHostTask(context, Xs4AuditActivity::class.java.name)) {
                intent
            } else {
                PlayerOrientationTrampolineActivity.wrapIfNeeded(
                    context = context,
                    targetIntent = intent,
                    targetOrientation = targetOrientation,
                    inMultiWindowMode = resolveMultiWindowMode(context),
                )
            }
            context.startActivity(launchIntent)
            LaunchResult.Success
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Could not start System4 AIN audit", failure)
            LaunchResult.Failure.StartFailed(null)
        }
    }

    /**
     * ONS 非独立存档创建失败时也调用同一兜底；该 helper 只处理 `savedata` 结尾路径，
     * 因此 ONS 的 `save` 路径仍按旧行为返回 false（仅记告警继续下发 `--save-dir`）。
     * KR 的 `savedata` 兜底行为保持不变。
     */
    internal fun createSafDirectoryForStoragePath(context: Context, storagePath: String): Boolean {
        val normalized = storagePath.replace('\\', '/').trimEnd('/')
        val parsed = parseStoragePath(normalized) ?: return false
        val (volume, relative) = parsed
        val resolver = context.contentResolver
        for (perm in resolver.persistedUriPermissions) {
            val tree = perm.uri ?: continue
            val treeId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: continue
            val decodedTreeId = Uri.decode(treeId)
            if (!decodedTreeId.startsWith("$volume:", ignoreCase = true)) continue
            val treeRel = decodedTreeId.substringAfter(':', "")
            if (treeRel.isNotEmpty() && relative != treeRel && !relative.startsWith("$treeRel/")) continue
            var current = DocumentFile.fromTreeUri(context.applicationContext, tree) ?: continue
            val localRel = if (treeRel.isNotEmpty() && relative.startsWith("$treeRel/")) {
                relative.substring(treeRel.length + 1)
            } else {
                relative
            }
            var ok = true
            for (segment in localRel.split('/').filter { it.isNotBlank() }) {
                val next = current.findFile(segment)?.takeIf { it.isDirectory }
                    ?: current.createDirectory(segment)
                if (next == null || !next.isDirectory) {
                    ok = false
                    break
                }
                current = next
            }
            if (ok && current.name.equals("savedata", ignoreCase = true) && current.isDirectory) return true
        }
        return false
    }

    private fun parseStoragePath(path: String): Pair<String, String>? {
        // 主存储根按进程视角解析（安全文件夹内为 emulated/<uid>）；emulated/0 分支保留以兼容既有记录
        val primaryRoot = PrimaryStorageRoot.get()
        return when {
            path == primaryRoot -> "primary" to ""
            path.startsWith("$primaryRoot/") -> "primary" to path.substring(primaryRoot.length + 1)
            path == "/storage/emulated/0" -> "primary" to ""
            path.startsWith("/storage/emulated/0/") -> "primary" to path.substring("/storage/emulated/0/".length)
            path == "/sdcard" -> "primary" to ""
            path.startsWith("/sdcard/") -> "primary" to path.substring("/sdcard/".length)
            path.startsWith("/storage/") -> {
                val rest = path.substring("/storage/".length)
                val slash = rest.indexOf('/')
                if (slash <= 0) null else rest.substring(0, slash) to rest.substring(slash + 1)
            }
            else -> null
        }
    }

    /** 单游戏手动补丁结果（UI 层映射本地化文案）。 */
    enum class ArtemisManualPatchResult { SUCCESS, FAILED, GAME_DIR_UNRESOLVED, PERMISSION_REQUIRED }

    /** 手动「添加基础补丁」：强制重新解出 system.ini 等启动文件并应用 Android 化改写。 */
    suspend fun applyArtemisBasePatchManually(context: Context, game: ScanGame): ArtemisManualPatchResult =
        applyArtemisPatchManually(context, game) { path ->
            ArtemisPfsUnpacker.applyBasePatch(path, force = true)
        }

    /** 手动「添加Windows环境补丁」：解出 system.lua/init.lua 并把 game.os 强制为 windows。 */
    suspend fun applyArtemisWindowsEnvPatchManually(context: Context, game: ScanGame): ArtemisManualPatchResult =
        applyArtemisPatchManually(context, game) { path ->
            ArtemisPfsUnpacker.applyWindowsEnvPatch(path)
        }

    private suspend fun applyArtemisPatchManually(
        context: Context,
        game: ScanGame,
        action: (String) -> Boolean,
    ): ArtemisManualPatchResult = withContext(Dispatchers.IO) {
        if (game.engine != EngineType.ARTEMIS) return@withContext ArtemisManualPatchResult.FAILED
        val path = resolveGameDirectory(context, game)
        requestGameStorageAccess(context, game, path)?.let {
            return@withContext ArtemisManualPatchResult.PERMISSION_REQUIRED
        }
        if (path == null) return@withContext ArtemisManualPatchResult.GAME_DIR_UNRESOLVED
        if (action(path)) ArtemisManualPatchResult.SUCCESS else ArtemisManualPatchResult.FAILED
    }

    internal fun hasMeaningfulPatchContent(bytes: ByteArray): Boolean =
        bytes.any { byte ->
            val value = byte.toInt() and 0xFF
            value > 0x20 && value != 0xFE && value != 0xFF
        }

    /**
     * 「启动文件」选择器数据：候选文件名列表 + 当前生效项，一次读取供弹窗展示。
     *
     * 目录枚举分两级：真实路径 File 直读（内置存储 / 已授予“所有文件访问”）；不可用
     * （SD 卡未授权时 `listFiles` 静默返回空）则回退 SAF 子项查询。确认仍只写
     * [ScanGame.launchFile]：启动侧 SD 卡经 SAF 镜像读取，不依赖真实路径可枚举。
     */
    internal fun launchFileOptions(context: Context, game: ScanGame): LaunchFileOptions {
        val path = resolveGameDirectory(context, game)
        val entries = readLaunchFileEntries(context, game, path)
        return when (game.engine) {
            // CatSystem2 用 Windows exe 候选（过滤干扰项并按可信度排序）；
            // CatSystem2 额外接受 .bin（Runtime 可能被改名/改扩展名）并优先 cs2.exe。
            // YU-RIS 不在其列：外置宿主直接吃游戏目录，操作面板已不为它显示「启动文件」。
            EngineType.CATSYSTEM2 -> LaunchFileCandidates.windowsOptions(
                entries,
                launchFileDirName(path, game.title),
                game.engine,
                game.launchFile,
            )
            EngineType.XSYS4 -> LaunchFileOptions(
                names = entries.map { it.name }.filter(Xs4Entry::isEntryName).sortedWith(String.CASE_INSENSITIVE_ORDER),
                current = game.launchFile,
            )
            else -> LaunchFileOptions(
                names = LaunchFileCandidates.krkrNames(entries),
                current = LaunchFileCandidates.krkrCurrentName(entries, game),
            )
        }
    }

    /** 候选目录枚举：真实路径优先；File 直读不可用（null 或空）时回退 SAF（SD 卡常见）。 */
    private fun readLaunchFileEntries(
        context: Context,
        game: ScanGame,
        path: String?,
    ): List<LaunchFileEntry> {
        if (path != null) {
            val files = runCatching { File(path).listFiles() }.getOrNull()
            if (!files.isNullOrEmpty()) {
                return files.filter { it.isFile }.map { LaunchFileEntry(it.name, it.length()) }
            }
        }
        return readSafLaunchFileEntries(context, game.uri)
    }

    /** 经 SAF 查询游戏目录子项；查询失败返回空列表（弹窗按空态提示，不阻断其它功能）。 */
    private fun readSafLaunchFileEntries(context: Context, uriText: String): List<LaunchFileEntry> {
        val uri = runCatching { Uri.parse(uriText) }.getOrNull() ?: return emptyList()
        if (!uri.scheme.equals("content", ignoreCase = true)) return emptyList()
        return runCatching {
            // 扫描保存的是树内子文档 URI；纯树 URI 退回树根文档 id
            val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                ?: DocumentsContract.getTreeDocumentId(uri)
            val childrenUri = if (DocumentsContract.isTreeUri(uri)) {
                DocumentsContract.buildChildDocumentsUriUsingTree(uri, documentId)
            } else {
                DocumentsContract.buildChildDocumentsUri(uri.authority, documentId)
            }
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            buildList {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(0) ?: continue
                        if (cursor.getString(1) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                        add(LaunchFileEntry(name, if (cursor.isNull(2)) 0L else cursor.getLong(2)))
                    }
                }
            }
        }.onFailure { error ->
            Log.w(TAG, "SAF launch file query failed uri=$uriText", error)
        }.getOrDefault(emptyList())
    }

    /** 候选排序用的目录名：真实路径可用时取目录名，否则回退游戏标题（扫描/手动添加默认均为目录名）。 */
    private fun launchFileDirName(path: String?, title: String): String =
        path?.let { runCatching { File(it).name }.getOrNull() }?.takeIf { it.isNotBlank() } ?: title

    /** 文件型外置入口使用解析出的文件父目录，包装目录仍使用自身。 */
    private fun resolveLaunchEntryDirectory(context: Context, game: ScanGame): String? {
        val uriText = game.uri.trim()
        val path = GamePathUtils.resolveLocalPath(context, uriText) ?: return null
        return resolveLaunchEntryPath(uriText, path, game.launchTarget)
    }

    /** 将已解析的入口路径转成外置模块所需的目录。 */
    internal fun resolveLaunchEntryPath(uriText: String, path: String, launchTarget: String): String? {
        val entry = File(path)
        if (!entry.isAbsolute) return null
        // 纯 tree URI 映射的是树根；混合 URI 按实际子文档判断。
        val isPureTreeUri = uriText.startsWith("content://") && uriText.contains("/tree/") && !uriText.contains("/document/")
        // 包装目录记录（uri=目录、launchTarget=目录内 SWF）与单文件记录（uri=SWF）都会带
        // .swf 的 launchTarget；只有映射路径本身就是该入口文件时才取父目录，否则目录会丢一级。
        val launchName = launchTarget.substringAfterLast('/').trim()
        val mappedIsEntryFile = path.endsWith(".swf", ignoreCase = true) ||
            (launchName.endsWith(".swf", ignoreCase = true) && entry.name.equals(launchName, ignoreCase = true))
        // 刻意在确认文件存在之前返回目录：缺少「所有文件访问」权限时 File.isDirectory/isFile
        // 都会失败，仍按入口名称判断文件及其父目录。
        return when {
            isPureTreeUri -> path
            entry.isDirectory -> entry.absolutePath
            entry.isFile -> entry.parentFile?.absolutePath
            mappedIsEntryFile -> entry.parentFile?.absolutePath
            else -> path
        }
    }

    private fun resolveGameDirectory(context: Context, game: ScanGame): String? {
        val uriText = game.uri
        if (game.engine == EngineType.SYSTEMNNN) return SystemNnnGameDirectory.accessible(context, uriText)?.absolutePath
        if (game.engine == EngineType.ETHORNELL) {
            return try {
                val uri = Uri.parse(uriText)
                if (uri.scheme == "content" && uri.authority != "com.android.externalstorage.documents") return null
                val mapped = GamePathUtils.safUriToPath(uriText) ?: return null
                val file = File(mapped)
                // Resolve identity/provider/containment first. Actual access is tested only after
                // requestGameStorageAccess, so an unreadable directory can reach the grant UI.
                if (!file.isAbsolute) return null
                // Provider/path validation is lexical until the storage permission gate. Canonical
                // containment and actual readability are checked during Ethornell launch preparation.
                if (uri.scheme == "content") {
                    val allowed = ethornellStorageRoot(mapped) ?: return null
                    if (!file.toPath().normalize().startsWith(allowed.toPath())) return null
                }
                file.absolutePath
            } catch (_: java.io.IOException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        if (requiresPhysicalSaveHandoff(game.engine)) return GamePathUtils.resolveMajiroDirectory(context, uriText)
        return GamePathUtils.resolveLocalDirectory(context, uriText, allowSafOnly = game.engine == EngineType.KIRIKIRI)
    }
}

/** 「启动文件」选择器数据（见 [EngineLauncher.launchFileOptions]）：候选名 + 当前生效项。 */
internal data class LaunchFileOptions(
    val names: List<String>,
    val current: String?,
)

internal fun effectiveRpgMakerModEnabled(
    engine: EngineType,
    perGameOverride: Boolean?,
    globalDefault: Boolean,
): Boolean = EffectiveEngineSettings.resolveRpgMakerModEnabled(engine, perGameOverride, globalDefault)

/**
 * 字体 extras 装配（纯函数，JVM 可断言接线）：值来自 ResolvedEngineSettings；scope extra
 * 仅在游戏作用域出现（缺省=引擎 scopeWriteTarget 落全局文件，无回落）。FORCE_DEFAULT_FONT 保持 Boolean
 * 类型（引擎侧按 getBooleanExtra 读取，字符串化会导致恒读默认 false）。全局参照 extras
 * 恒下发：GlobalPreference.xml 全仓仅 launcher 一个写入者，引擎在 game scope 写入后据其
 * 回收与参照不一致的全局陈旧带标记注入项（旧版泄漏自愈判据，见 LaunchContract.FONT_GLOBAL_*）。
 */
internal fun krFontLaunchExtras(
    defaultFont: String,
    defaultFontGameScope: Boolean,
    forceFont: Boolean,
    forceFontGameScope: Boolean,
    globalDefaultFont: String,
    globalForceFont: Boolean,
): List<Pair<String, Any>> = buildList {
    add(LaunchContract.DEFAULT_FONT to defaultFont)
    add(LaunchContract.FONT_GLOBAL_DEFAULT to globalDefaultFont)
    if (defaultFontGameScope) add(LaunchContract.FONT_SCOPE_DEFAULT to LaunchContract.SCOPE_GAME)
    add(LaunchContract.FORCE_DEFAULT_FONT to forceFont)
    add(LaunchContract.FONT_GLOBAL_FORCE to globalForceFont)
    if (forceFontGameScope) add(LaunchContract.FONT_SCOPE_FORCE to LaunchContract.SCOPE_GAME)
}

/**
 * Ren'Py 自动选版本、却没读到游戏的 script_version 时，所选模块只来自扫描记录，可能已过期。
 * 此时模块缺失不一定是真缺失，启动流程应先申请存储权限，授权后再次启动会重新读取版本。
 */
internal fun renpyModuleChoiceUnverified(
    engine: EngineType,
    configuredRenpyVersion: String?,
    scriptRenpyVersion: String?,
): Boolean = engine == EngineType.RENPY &&
    scriptRenpyVersion == null &&
    ExternalEngineModuleRegistry.moduleForRenpyVersion(configuredRenpyVersion) == null
