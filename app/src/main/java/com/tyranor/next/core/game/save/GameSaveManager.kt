package com.tyranor.next.core.game.save

import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.AgeExternalEngineModule
import com.tyranor.next.core.engine.external.MajiroExternalEngineModule
import com.tyranor.next.core.engine.external.MinoriExternalEngineModule
import com.tyranor.next.core.engine.external.QlieExternalEngineModule
import com.tyranor.next.core.engine.external.ShiinaRioExternalEngineModule
import com.tyranor.next.core.engine.external.ShiinaRioHostContract
import com.tyranor.next.core.game.launch.CmvsLaunchFiles
import com.tyranor.next.core.game.model.CmvsPaths
import com.tyranor.next.core.game.launch.EthornellOperationGate
import com.tyranor.next.core.game.manual.AndroidAppGames
import com.tyranor.next.core.game.model.EthornellPaths
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.SystemNnnGameDirectory
import com.tyranor.next.core.game.save.sync.migratesSavesOnExternalLaunch
import com.tyranor.next.core.game.save.sync.requiresPhysicalSaveHandoff
import com.tyranor.next.core.game.save.sync.restoresInterruptedImportOnLaunch
import com.tyranor.next.core.game.save.sync.SaveSyncException
import com.tyranor.next.core.game.model.Xs35Paths
import com.tyranor.next.core.game.model.Xs4Paths
import com.tyranor.next.core.game.save.sync.SaveSyncLocks
import com.tyranor.next.core.game.save.sync.SaveSyncRuntime
import com.tyranor.next.core.game.save.sync.SaveSyncService
import com.tyranor.next.core.game.save.sync.saveDirectoryKey
import com.tyranor.next.core.engine.runtime.RuntimeModuleBindings
import com.tyranor.next.core.engine.runtime.RuntimeModuleDiscovery
import com.tyranor.next.core.engine.runtime.RuntimeModuleDiscoveryResult
import com.tyranor.next.core.engine.runtime.RuntimeModuleDescriptor
import com.tyranor.next.core.engine.runtime.RuntimeModuleSaveSpec
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.game.storage.SystemNnnCopyStore
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.runtime.systemnnn.SystemNnnHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.asContextElement
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class GameSaveManager(private val context: Context) {
    private val appContext = context.applicationContext
    private data class RuntimeSaveAccess(val gameUri: String, val snapshot: RuntimeSaveCapabilitySnapshot)
    private val runtimeSaveAccess = ThreadLocal<RuntimeSaveAccess?>()

    data class SaveLocation(
        val directory: File?,
        @get:StringRes val descriptionRes: Int,
        val available: Boolean,
        /** 存档路径被 SD 镜像强制接管（与独立存档开关无关），UI 据此置灰开关并显示引导。 */
        val mirrorForced: Boolean = false,
    )

    enum class RuntimeSaveCapability { UNSUPPORTED, UNKNOWN, UNAVAILABLE, AVAILABLE }

    data class RuntimeSaveCapabilitySnapshot(
        val status: RuntimeSaveCapability,
        val location: SaveLocation?,
        val modulePackageName: String?,
        val declarationFingerprint: String?,
    )

    /** Current capability is re-read from the library and PackageManager on every call. */
    fun runtimeSaveCapability(game: ScanGame): RuntimeSaveCapabilitySnapshot {
        if (game.engine != EngineType.RUNTIME_MODULE || game.runtimeModulePackage.isNullOrBlank()) {
            return RuntimeSaveCapabilitySnapshot(RuntimeSaveCapability.UNSUPPORTED, null, null, null)
        }
        val current = GameLibraryFacade.loadGames(appContext).firstOrNull { it.uri == game.uri }
        if (current?.engine != EngineType.RUNTIME_MODULE || current.runtimeModulePackage != game.runtimeModulePackage) {
            return RuntimeSaveCapabilitySnapshot(RuntimeSaveCapability.UNSUPPORTED, null, game.runtimeModulePackage, null)
        }
        val discovery = RuntimeModuleDiscovery.discover(appContext)
        if (discovery !is RuntimeModuleDiscoveryResult.Success) {
            return RuntimeSaveCapabilitySnapshot(RuntimeSaveCapability.UNKNOWN, null, game.runtimeModulePackage, null)
        }
        val module = discovery.modules.firstOrNull { it.packageName == game.runtimeModulePackage }
            ?: return RuntimeSaveCapabilitySnapshot(RuntimeSaveCapability.UNKNOWN, null, game.runtimeModulePackage, null)
        if (game.runtimeModulePackage !in com.tyranor.next.core.settings.AppSettingsStore.getEnabledRuntimeModules(appContext)) {
            return RuntimeSaveCapabilitySnapshot(RuntimeSaveCapability.UNAVAILABLE, null, game.runtimeModulePackage, null)
        }
        val saves = module.saves ?: return RuntimeSaveCapabilitySnapshot(RuntimeSaveCapability.UNSUPPORTED, null, module.packageName, null)
        val location = resolveRuntimeSaveLocation(game, module, saves)
        return RuntimeSaveCapabilitySnapshot(
            if (location.available) RuntimeSaveCapability.AVAILABLE else RuntimeSaveCapability.UNAVAILABLE,
            location,
            module.packageName,
            saves.fingerprint,
        )
    }

    /** Resolves a declared third-party save directory without creating it. */
    fun resolveRuntimeSaveLocation(
        game: ScanGame,
        expectedPackageName: String? = null,
        expectedFingerprint: String? = null,
    ): SaveLocation {
        if (game.engine != EngineType.RUNTIME_MODULE || game.runtimeModulePackage.isNullOrBlank() ||
            (expectedPackageName != null && expectedPackageName != game.runtimeModulePackage)) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        val current = GameLibraryFacade.loadGames(appContext).firstOrNull { it.uri == game.uri }
        if (current?.engine != EngineType.RUNTIME_MODULE || current.runtimeModulePackage != game.runtimeModulePackage) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        val discovery = RuntimeModuleDiscovery.discover(appContext)
        if (discovery !is RuntimeModuleDiscoveryResult.Success) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        val module = discovery.modules.firstOrNull { it.packageName == game.runtimeModulePackage }
            ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        if (game.runtimeModulePackage !in com.tyranor.next.core.settings.AppSettingsStore.getEnabledRuntimeModules(appContext)) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        val saves = module.saves ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        if (expectedFingerprint != null && expectedFingerprint != saves.fingerprint) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        val pinned = runtimeSaveAccess.get()?.takeIf { it.gameUri == game.uri }?.snapshot
        if (pinned != null && (module.packageName != pinned.modulePackageName ||
                saves.fingerprint != pinned.declarationFingerprint)) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        return resolveRuntimeSaveLocation(game, module, saves).also { location ->
            if (pinned != null && (!location.available ||
                    location.directory?.canonicalPath != pinned.location?.directory?.canonicalPath)) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
        }
    }

    private fun resolveRuntimeSaveLocation(
        game: ScanGame,
        module: RuntimeModuleDescriptor,
        saves: RuntimeModuleSaveSpec,
    ): SaveLocation {
        val root = resolveGameDirectory(game)?.let(::File)
            ?: return SaveLocation(null, R.string.save_error_resolve_game_dir, false)
        return try {
            val rootSafe = checkedSyncDirectory(root)
            if (!rootSafe.isDirectory || !rootSafe.canRead() || !rootSafe.canExecute()) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
            val target = File(rootSafe, saves.directory)
            val safe = SavePathSafety.requireSafeRoot(target, rootSafe)
            if (safe.exists() && (!safe.isDirectory || !safe.canRead() || !safe.canExecute())) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
            SaveLocation(safe, R.string.save_location_engine_game_dir, true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            SaveLocation(null, R.string.save_location_engine_no_file_interface, false)
        }
    }

    private fun runtimeTransactionOwnership(
        game: ScanGame,
        capability: RuntimeSaveCapabilitySnapshot = runtimeSaveCapability(game),
    ): RuntimeSaveTransactionOwnership {
        if (capability.status != RuntimeSaveCapability.AVAILABLE || capability.location?.directory == null ||
            capability.modulePackageName.isNullOrBlank() || capability.declarationFingerprint.isNullOrBlank()) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        val root = resolveGameDirectory(game)?.let(::File)
            ?: throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED)
        val safeRoot = checkedSyncDirectory(root)
        return RuntimeSaveTransactionOwnership(appContext.noBackupFilesDir, safeRoot,
            capability.location.directory, game.uri, capability.modulePackageName,
            capability.declarationFingerprint)
    }

    private fun requireRuntimeSaveIdentity(
        game: ScanGame,
        expected: RuntimeSaveCapabilitySnapshot,
    ) {
        val current = runtimeSaveCapability(game)
        if (current.status != RuntimeSaveCapability.AVAILABLE ||
            current.modulePackageName != expected.modulePackageName ||
            current.declarationFingerprint != expected.declarationFingerprint ||
            current.location?.directory?.canonicalPath != expected.location?.directory?.canonicalPath) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
    }

    /** Library-wide lock discovery must not initialize every game's legacy saves. */
    internal fun directoryForIdentity(
        game: ScanGame,
        qlieRedirectOverride: Boolean? = null,
        qlieGameRootOverride: File? = null,
    ): File? {
        if (game.engine != EngineType.KIRIKIRI) {
            return resolveSaveLocation(game, qlieRedirectOverride, qlieGameRootOverride).directory
        }
        val root = resolveGameDirectory(game) ?: return null
        val settings = EngineSettingsResolver.resolve(appContext, game, root)
        return KrSaveDirectories.location(appContext, game, root, settings.krScopedSaveDir)
    }

    fun resolveSaveLocation(game: ScanGame): SaveLocation =
        resolveSaveLocation(game, qlieRedirectOverride = null, qlieGameRootOverride = null)

    internal fun resolveSaveLocation(
        game: ScanGame,
        qlieRedirectOverride: Boolean?,
        qlieGameRootOverride: File? = null,
    ): SaveLocation {
        if (game.engine == EngineType.RUNTIME_MODULE) {
            runtimeSaveAccess.get()?.takeIf { it.gameUri == game.uri }?.snapshot?.let { pinned ->
                return resolveRuntimeSaveLocation(game, pinned.modulePackageName, pinned.declarationFingerprint)
            }
            val capability = runtimeSaveCapability(game)
            return capability.location ?: SaveLocation(
                null,
                R.string.save_location_engine_no_file_interface,
                false,
            )
        }
        // 手动添加的安卓游戏无文件存档接口：先于目录解析返回（androidapp:// 无法解析为目录，
        // 否则会落到「无法解析游戏目录」的误导文案）
        if (AndroidAppGames.isAndroidApp(game)) {
            return SaveLocation(
                null,
                R.string.save_location_engine_no_file_interface,
                false,
            )
        }
        // Ruffle 的 SWF 记录指向文件本身，且外置模块没有 App 可管理的文件存档接口；
        // 先于目录解析返回，避免 SWF 文件 URI 落到「无法解析游戏目录」的误导文案。
        // Godot 的存档由各自宿主管理。
        if (game.engine == EngineType.RUFFLE ||
            game.engine == EngineType.GODOT3 || game.engine == EngineType.GODOT4
        ) {
            return SaveLocation(
                null,
                R.string.save_location_engine_no_file_interface,
                false,
            )
        }
        if (game.engine == EngineType.AGE) {
            return ageSaveLocation(resolveGameDirectory(game)?.let(::File), ::checkedSyncDirectory)
        }
        if (game.engine == EngineType.SHIINARIO) {
            return shiinaRioSaveLocation(resolveGameDirectory(game)?.let(::File), ::checkedSyncDirectory)
        }
        if (game.engine == EngineType.IMPACTO) {
            return impactoSaveLocation(
                resolveGameDirectory(game)?.let(::File), game.launchTarget, game.uri, ::checkedSyncDirectory,
            )
        }
        if (game.engine == EngineType.MINORI) {
            return minoriSaveLocation(resolveGameDirectory(game)?.let(::File), game.uri, ::checkedSyncDirectory)
        }
        if (requiresPhysicalSaveHandoff(game.engine)) {
            return majiroSaveLocation(resolveGameDirectory(game)?.let(::File), game.uri, ::checkedSyncDirectory)
        }
        // Android 11+ Ren'Py modules write to <game root>/saves, including removable storage.
        // Older systems may redirect to the module's private directory, which we do not manage.
        if (game.engine == EngineType.RENPY) {
            val sdkInt = Build.VERSION.SDK_INT
            val root = if (supportsFileSaves(game.engine, sdkInt)) resolveGameDirectory(game)?.let(::File) else null
            return renpySaveLocation(root, sdkInt)
        }
        // QLIE：关闭外置存档重定向时直接返回无文件存档接口（即使目录当前不可解析）；开启时管理 <GAME_DIR>/SaveData/。
        if (game.engine == EngineType.QLIE) {
            val redirect = qlieRedirectOverride
                ?: (EngineSettingsResolver.resolve(appContext, game, null).qlie.externalSaveRedirect != false)
            val root = if (redirect) (qlieGameRootOverride ?: resolveGameDirectory(game)?.let(::File)) else null
            return qlieSaveLocation(
                root,
                redirect,
                game.uri,
                ::checkedSyncDirectory,
                QlieExternalEngineModule::isValidGameDirectory,
            )
        }
        // CMVS: the engine writes saveNNN.dat/system.dat into the private user dir,
        // independent of whether the shared-storage game root can be resolved.
        if (game.engine == EngineType.CMVS) {
            val directory = com.tyranor.next.core.game.model.CmvsPaths
                .userDataDir(appContext.filesDir, game.uri)
            return SaveLocation(
                directory,
                R.string.save_location_engine_scoped,
                directory.isDirectory || directory.mkdirs(),
            )
        }
        // The same game-local root is used by preflight, the player and save management.
        if (game.engine == EngineType.ETHORNELL) {
            val directory = try {
                val root = resolveGameDirectory(game)?.let(::File)
                root?.let {
                    val expected = EthornellPaths.gameUserDataDir(it)
                    EthornellPaths.validateGameUserDataDir(it, expected.absolutePath)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
            return SaveLocation(
                directory,
                R.string.save_location_engine_game_dir,
                directory != null && EthornellSaveCapability.available,
            )
        }
        val root = resolveGameDirectory(game)
            ?: return SaveLocation(null, R.string.save_error_resolve_game_dir, false)
        // 三级设置统一解析（应用级 + 单游戏覆盖），避免本类重复逐字段合并（P0-3）
        val settings = EngineSettingsResolver.resolve(appContext, game, root)

        return when (game.engine) {
            EngineType.KIRIKIRI -> {
                val mirror = GamePathUtils.isRemovableStoragePath(root)
                val directory = KrSaveDirectories.resolve(appContext, game, root, settings.krScopedSaveDir)
                    ?: return SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
                val label = when {
                    mirror -> R.string.save_location_krkr_sd_mirror
                    settings.krScopedSaveDir -> R.string.save_location_krkr_scoped
                    else -> R.string.save_location_krkr_game_dir
                }
                SaveLocation(directory, label, true, mirrorForced = mirror)
            }
            EngineType.ONS -> {
                if (settings.ons.scopedSaveDir) {
                    val external = appContext.getExternalFilesDir(null)
                        ?: return SaveLocation(null, R.string.save_error_ons_external_unavailable, false)
                    SaveLocation(File(File(external, "save"), File(root).name), R.string.save_location_ons_scoped, true)
                } else {
                    SaveLocation(File(root, "save"), R.string.save_location_ons_game_dir, true)
                }
            }
            EngineType.TYRANO,
            EngineType.RPG_MV,
            EngineType.RPG_MZ -> {
                // Tyrano 与 RPG Maker Web 共用 TyranoActivity，存档目录开关保持同一套配置。
                if (settings.webScopedSaveDir) {
                    val external = appContext.getExternalFilesDir(null)
                        ?: return SaveLocation(null, R.string.save_error_tyrano_external_unavailable, false)
                    SaveLocation(
                        File(File(File(external, "save"), "tyrano"), GamePathUtils.safeSaveName(root)),
                        R.string.save_location_engine_scoped,
                        true,
                    )
                } else {
                    SaveLocation(
                        File(root, "savedata"),
                        R.string.save_location_engine_game_dir,
                        true,
                    )
                }
            }
            EngineType.VN, EngineType.WEB_OTHER, EngineType.RPGMAKER,
            // AGE、ShiinaRio、Majiro、MAGES.、Minori、Ren'Py 和 QLIE 在前面解析外置宿主的游戏内存档。
            EngineType.AGE, EngineType.SHIINARIO, EngineType.MAJIRO, EngineType.IMPACTO, EngineType.MINORI,
            EngineType.RENPY, EngineType.QLIE,
            // RUFFLE 在函数开头已提前返回（外置模块无 App 可管理的文件存档接口），此分支仅为 when 完备性
            EngineType.RUFFLE, EngineType.GODOT3, EngineType.GODOT4, EngineType.N2SYSTEM, EngineType.AI5WIN,
            // 第三方运行时模块无统一存档接口，此分支仅为 when 完备性
            EngineType.RUNTIME_MODULE,
            // ETHORNELL returns its game-local user root above; exhaustive fallback only.
            EngineType.ETHORNELL,
            EngineType.PSP, EngineType.NINTENDO_SWITCH, EngineType.CATSYSTEM2, EngineType.PC,
            // ANDROID_APP 在函数开头已提前返回（无文件存档接口），此分支仅为 when 完备性
            EngineType.ANDROID_APP ->
                SaveLocation(null, R.string.save_location_engine_no_file_interface, false)
            EngineType.ARTEMIS -> SaveLocation(File(root), R.string.save_location_artemis_game_dir, true)
            EngineType.SIGLUS -> SaveLocation(
                File(root, "savedata"),
                R.string.save_location_engine_game_dir,
                true,
            )
            // RealLive：存档固定在游戏目录 savedata_rs/
            EngineType.REALLIVE -> SaveLocation(
                File(root, "savedata_rs"),
                R.string.save_location_engine_game_dir,
                true,
            )
            // AVG32（SAVE.INI）/ UK2（FLAGnn.DAT）：存档是游戏目录内的单个/多个文件，
            // 以「白名单过滤 + 导入后恢复其余游戏文件」方式纳入统一管理（与 ARTEMIS 的
            // 「存档目录即游戏根」语义一致，见 excludeFor/restoresExcludedFromBackup）。
            EngineType.AVG32,
            EngineType.UK2 -> SaveLocation(
                File(root),
                R.string.save_location_engine_game_dir,
                true,
            )
            // FVP（rfvp）：存档固定在游戏目录 save/（rfvp_s###.bin，读取兼容 s###.bin）
            EngineType.FVP -> SaveLocation(
                File(root, "save"),
                R.string.save_location_engine_game_dir,
                true,
            )
            // SoftPAL（sena-rs）：上游固定写游戏目录 save/（saveNNN.dat / continue.dat / sena_rs/*），
            // 无 save-root 参数；可写性以游戏根为准（启动前置同样以根可写为门槛）。
            EngineType.SOFTPAL -> softpalSaveLocation(File(root))
            // System35（xsystem35）：独立存档开（默认）→ 应用外部存档目录；关闭 → `<生效游戏目录>/save`。
            // 目录推导与启动侧 ensureXs35SaveDir / XS35_SAVE_DIR 共用 Xs35Paths（单一实现，禁止两侧各自推导）。
            EngineType.XSYS35 -> {
                if (settings.xs35ScopedSaveDir) {
                    val external = appContext.getExternalFilesDir(null)
                        ?: return SaveLocation(null, R.string.save_error_xsys35_external_unavailable, false)
                    SaveLocation(
                        Xs35Paths.scopedSaveDir(external, root),
                        R.string.save_location_engine_scoped,
                        true,
                    )
                } else {
                    SaveLocation(
                        Xs35Paths.gameDirSaveDir(Xs35Paths.effectiveGameDir(File(root))),
                        R.string.save_location_engine_game_dir,
                        true,
                    )
                }
            }
            // System4（xsystem4）：独立存档开（默认）→ 应用外部存档目录；关闭 → `<游戏根>/<SaveFolder>`（经校验）。
            // 目录推导与启动侧 ensureXs4SaveDir / XS4_SAVE_DIR 共用 Xs4Paths（单一实现）。
            // 关闭分支读取 ini，本函数须在 IO 线程调用（与 XSYS35 同约束）。
            EngineType.XSYS4 -> {
                if (settings.xs4ScopedSaveDir) {
                    val external = appContext.getExternalFilesDir(null)
                        ?: return SaveLocation(null, R.string.save_error_xsys4_external_unavailable, false)
                    SaveLocation(
                        Xs4Paths.scopedSaveDir(external, root),
                        R.string.save_location_engine_scoped,
                        true,
                    )
                } else {
                    SaveLocation(
                        Xs4Paths.gameDirSaveDir(File(root), game.launchFile),
                        R.string.save_location_engine_game_dir,
                        true,
                    )
                }
            }
            // YU-RIS：存档固定在游戏目录 save/（经 Winlator 运行但落盘在游戏目录，可纳入统一存档管理）
            EngineType.YURIS -> SaveLocation(
                File(root, "save"),
                R.string.save_location_engine_game_dir,
                true,
            )
            // EasyRPG：外置宿主 APK 启动前创建 <GAME_DIR>/saves 并以 --save-path 写入，直接纳入统一存档管理
            EngineType.EASYRPG -> easyRpgSaveLocation(File(root))
            EngineType.SYSTEMNNN -> {
                val directory = try {
                    SystemNnnHost.saveDirectory(appContext, File(root))
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
                SaveLocation(directory, R.string.save_location_engine_game_dir, directory != null)
            }
            EngineType.UNKNOWN -> SaveLocation(null, R.string.save_location_unknown_unsupported, false)
        }
    }

    /**
     * Tyrano 家族（Tyrano/MV/MZ）的有效存档目录：独立存档开关开启时为外部私有目录
     * （需要外部存储可用，不可用时返回 null，调用方应跳过而非回退游戏根），否则
     * `<游戏根>/savedata`。与 engine 宿主 resolveSaveDirectory 语义一致；
     * 开关生效值统一经 [EngineSettingsResolver] 的 webScopedSaveDir 获取（单一事实源）。
     */
    fun effectiveTyranoFamilySaveDirectory(gameId: String, root: String, scoped: Boolean): File? {
        if (!scoped) return File(root, "savedata")
        val external = appContext.getExternalFilesDir(null) ?: return null
        return File(File(File(external, "save"), "tyrano"), GamePathUtils.safeSaveName(root))
    }

    suspend fun listSaveFiles(game: ScanGame, strict: Boolean = false, expectedDirectory: File? = null): List<File> {
        if (game.engine == EngineType.SYSTEMNNN) {
            return try {
                withSystemNnnSaveFiles(game, expectedDirectory) { it }
            } catch (failure: GameSaveException) {
                if (strict) throw failure
                manualSaveFailureCode(failure)?.let { code ->
                    AppDiagnostics.record(AppDiagnosticOperation.GAME_SAVE, "LIST", code)
                }
                emptyList()
            }
        }
        if (game.engine == EngineType.ETHORNELL) {
            // Sync snapshots must distinguish an empty save from unavailable or busy data;
            // otherwise an empty fingerprint could retire a pending upload session.
            if (strict) return ethornellOperation(game) { store ->
                expectedDirectory?.let { store.validateRoot(checkedSyncDirectory(it)) }
                store.listFiles()
            }
            // Existing SaveUI refresh does not catch errors. Busy/disabled data
            // has no safe snapshot; action methods still throw typed failures.
            if (!EthornellSaveCapability.available) return emptyList()
            return EthornellOperationGate.exclusive {
                try {
                    if (EthornellOperationGate.isSaveBusy(appContext)) emptyList()
                    else ethornellStore(game).listFiles()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: IOException) {
                    AppDiagnostics.record(AppDiagnosticOperation.GAME_SAVE, "LIST", error = failure)
                    emptyList()
                } catch (failure: SecurityException) {
                    AppDiagnostics.record(AppDiagnosticOperation.GAME_SAVE, "LIST", "PERMISSION")
                    emptyList()
                }
            }
        }
        return listDirectorySaveFiles(game, resolveSaveLocation(game),
            strict || game.engine == EngineType.RUNTIME_MODULE, expectedDirectory)
    }

    private fun listDirectorySaveFiles(
        game: ScanGame,
        location: SaveLocation,
        strict: Boolean = false,
        expectedDirectory: File? = null,
    ): List<File> {
        val resolved = location.directory ?: return emptyList()
        val strictPaths = strict || game.engine == EngineType.QLIE || migratesSavesOnExternalLaunch(game.engine)
        val directory = if (strictPaths) checkedSyncDirectory(resolved) else resolved
        if (expectedDirectory != null && directory != checkedSyncDirectory(expectedDirectory)) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        if (!directory.exists()) return emptyList()
        if (!directory.isDirectory) {
            if (strictPaths) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            return emptyList()
        }
        return buildList {
            collectFiles(directory, this, excludeFor(game), location.mirrorForced, strictPaths)
        }
    }

    internal data class SaveListSnapshot(
        val location: SaveLocation,
        val fileCount: Int,
        val hasImportedResources: Boolean = false,
    )

    internal suspend fun inspectSaves(game: ScanGame): SaveListSnapshot {
        if (game.engine == EngineType.SYSTEMNNN) return withSystemNnnSourceLock(game) {
            val location = resolveSaveLocation(game)
            val count = if (location.available) {
                val store = systemNnnStore(game, location.directory)
                store.access { store.files().size }
            } else 0
            SaveListSnapshot(location, count, hasImportedSystemNnnResources(game))
        }
        val location = resolveSaveLocation(game)
        val files = if (game.engine == EngineType.ETHORNELL) listSaveFiles(game)
        else listDirectorySaveFiles(game, location)
        return SaveListSnapshot(location, files.size)
    }

    internal enum class ManualSaveOperation { ACCESS, EXPORT, IMPORT, DELETE, IMPORT_LEGACY }

    private fun manualSaveFailureCode(failure: Exception): String? = when (failure) {
        is GameSaveException -> when (failure.code) {
            SaveErrorCode.ENGINE_RUNNING, SaveErrorCode.SAVE_DIR_IN_USE -> null
            else -> failure.code.name
        }
        is SaveSyncException -> failure.code.name
        else -> "FAILED"
    }

    /** Manual operations for these engines share save-directory admission with launch and sync. */
    internal suspend fun <T> withManualSaveAccess(
        game: ScanGame,
        operation: ManualSaveOperation = ManualSaveOperation.ACCESS,
        action: suspend () -> T,
    ): T {
        return AppDiagnostics.observeFailure(
            AppDiagnosticOperation.GAME_SAVE, operation.name, reason = ::manualSaveFailureCode,
        ) {
            if (game.engine != EngineType.RENPY && game.engine != EngineType.EASYRPG &&
                game.engine != EngineType.QLIE &&
                game.engine != EngineType.RUNTIME_MODULE && game.engine != EngineType.XSYS4 &&
                !migratesSavesOnExternalLaunch(game.engine)) return@observeFailure action()
            val runtimeBefore = if (game.engine == EngineType.RUNTIME_MODULE) {
                runtimeSaveCapability(game).takeIf { it.status == RuntimeSaveCapability.AVAILABLE }
                    ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            } else null
            val directory = runtimeBefore?.location?.directory ?: syncSaveDirectory(game)
            val key = saveDirectoryKey(game.engine, directory)
            SaveSyncLocks.active(key) {
                SaveSyncLocks.mutation(key) {
                    currentCoroutineContext().ensureActive()
                    if (game.engine == EngineType.RUNTIME_MODULE) {
                        val current = runtimeSaveCapability(game)
                        if (current.status != RuntimeSaveCapability.AVAILABLE ||
                            current.modulePackageName != runtimeBefore?.modulePackageName ||
                            current.declarationFingerprint != runtimeBefore?.declarationFingerprint ||
                            current.location?.directory?.canonicalPath != directory.canonicalPath) {
                            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                        }
                    } else if (syncSaveDirectory(game) != directory) {
                        throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                    }
                    if (SaveSyncRuntime.isGameRunning(appContext, game)) throw GameSaveException(SaveErrorCode.ENGINE_RUNNING)
                    if (game.engine == EngineType.XSYS4 || game.engine == EngineType.QLIE ||
                        migratesSavesOnExternalLaunch(game.engine)
                    ) {
                        SaveSyncRuntime.requireLaunchAvailable(appContext, key)
                    }
                    val result = if (runtimeBefore != null) {
                        withContext(runtimeSaveAccess.asContextElement(RuntimeSaveAccess(game.uri, runtimeBefore))) { action() }
                    } else action()
                    if (runtimeBefore != null) {
                        currentCoroutineContext().ensureActive()
                        val current = runtimeSaveCapability(game)
                        if (current.status != RuntimeSaveCapability.AVAILABLE ||
                            current.modulePackageName != runtimeBefore.modulePackageName ||
                            current.declarationFingerprint != runtimeBefore.declarationFingerprint ||
                            current.location?.directory?.canonicalPath != directory.canonicalPath) {
                            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                        }
                    }
                    result
                }
            }
        }
    }

    internal suspend fun importLegacyXs4Saves(game: ScanGame, sourceTree: Uri): Xs4LegacySaveImport.Result {
        if (game.engine != EngineType.XSYS4) throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED)
        val caller = currentCoroutineContext()
        return withManualSaveAccess(game, ManualSaveOperation.IMPORT_LEGACY) {
            val target = syncSaveDirectory(game)
            val gameRoot = resolveGameDirectory(game)?.let(::File)
                ?: throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED)
            withXs4LegacyImport {
                Xs4LegacySaveImport.importSelected(appContext, sourceTree, target, legacyXs4Ini(gameRoot, game.launchFile)) {
                    caller.ensureActive()
                }
            }
        }
    }

    /** The launch coordinator already owns save-directory admission when it calls this. */
    internal fun importLegacyXs4SavesOnLaunch(
        game: ScanGame,
        gameRoot: File,
        target: File,
        checkCancelled: () -> Unit,
    ): Xs4LegacySaveImport.Result? {
        if (game.engine != EngineType.XSYS4) return null
        return withXs4LegacyImport {
            Xs4LegacySaveImport.importDiscovered(
                appContext, checkedSyncDirectory(target), legacyXs4Ini(gameRoot, game.launchFile), checkCancelled,
            )
        }
    }

    private fun legacyXs4Ini(root: File, launchFile: String?): File? =
        com.core.xsys4.Xs4Entry.resolve(root, launchFile)?.takeIf { it.extension.equals("ini", true) }
            ?: Xs4Paths.resolveIniFile(root)

    private fun <T> withXs4LegacyImport(operation: () -> T): T = synchronized(importLock) {
        synchronized(RpgSaveSyncState.INTEROP_LOCK) {
            try {
                operation()
            } catch (failure: GameSaveException) {
                throw failure
            } catch (failure: IOException) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = failure)
            } catch (failure: SecurityException) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = failure)
            } catch (failure: IllegalArgumentException) {
                throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED, cause = failure)
            }
        }
    }

    /** 存档导出格式：Tyranor 原生 / JoiPlay+PC 标准（仅 RPG Maker MV/MZ 可选，内容字节一致仅换名）。 */
    enum class ExportFormat { TYRANOR, STANDARD }

    @Throws(IOException::class)
    suspend fun exportToZip(
        game: ScanGame,
        destinationUri: Uri,
        format: ExportFormat = ExportFormat.TYRANOR,
        strict: Boolean = false,
        expectedDirectory: File? = null,
    ): Int {
        if (game.engine == EngineType.SYSTEMNNN) {
            return withSystemNnnSaveTarget(game, expectedDirectory) { store ->
                store.access {
                    val files = store.files()
                    if (files.isEmpty()) throw GameSaveException(SaveErrorCode.NO_EXPORTABLE_FILES)
                    val output = appContext.contentResolver.openOutputStream(destinationUri, "w")
                        ?: throw GameSaveException(SaveErrorCode.CREATE_EXPORT_ZIP)
                    ZipOutputStream(output).use { zip ->
                        for ((name, file) in files) {
                            zip.putNextEntry(ZipEntry(safeZipEntryName(name)).apply { time = file.lastModified() })
                            file.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }
                    }
                    files.size
                }
            }
        }
        requireCmvsIdle(game.engine)
        if (game.engine == EngineType.ETHORNELL) return ethornellOperation(game) { store ->
            store.export {
                appContext.contentResolver.openOutputStream(destinationUri, "w")
                    ?: throw GameSaveException(SaveErrorCode.CREATE_EXPORT_ZIP)
            }
        }
        val location = resolveSaveLocation(game)
        val resolved = location.directory ?: throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED)
        val strictPaths = usesStrictSavePaths(game.engine, strict)
        val source = if (strictPaths) checkedSyncDirectory(resolved) else resolved
        if (expectedDirectory != null && source != checkedSyncDirectory(expectedDirectory)) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        if (!source.isDirectory) throw GameSaveException(SaveErrorCode.NO_EXPORTABLE_FILES)
        val rename = exportRename(game.engine, format)
        val encodePayload = exportPayloadEncoder(game.engine, format)
        // 只有最终条目名是标准存档名时才转码：重命名映射做不到的键会保留原名
        // （如插件自定义的 `plugin.bin`），把它的明文 JSON 压成 deflate 会让导入侧
        // 按字节复制回来后无法还原。
        val standardNameOnly: (String) -> Boolean = { name ->
            RpgSaveFormat.isStandardName(name.substringAfterLast('/'), game.engine)
        }
        val output = appContext.contentResolver.openOutputStream(destinationUri, "w")
            ?: throw GameSaveException(SaveErrorCode.CREATE_EXPORT_ZIP)
        ZipOutputStream(output).use { zip ->
            val entries = mutableSetOf<String>()
            val count = writeZipContents(
                source, source, zip, entries, excludeFor(game), rename,
                location.mirrorForced, strictPaths, encodePayload, standardNameOnly,
                markTyranorSaveRoot = game.engine == EngineType.QLIE,
            )
            if (count == 0) throw GameSaveException(SaveErrorCode.NO_EXPORTABLE_FILES)
            return count
        }
    }

    /**
     * 导出时的条目重命名规则：仅 RPG Maker MV/MZ 在「标准模式」下把 Tyranor 名换成标准名。
     * 同时反解引擎写入的哈希名（`key_<sha256>.bin`）；无法映射的文件保留原名。
     */
    private fun exportRename(engine: EngineType, format: ExportFormat): ((String) -> String)? {
        if (format != ExportFormat.STANDARD || !RpgSaveFormat.isRpgWebEngine(engine)) return null
        return { name ->
            RpgSaveFormat.tyranorToStandard(name, engine)
                ?: RpgSaveFormat.hashedToStandardName(name, engine)
                ?: name
        }
    }

    /**
     * 导出时的载荷转码规则（**仅 MZ**）：引擎侧存的是明文 JSON，标准 `.rmmzsave` 是 deflate 流，
     * 必须补一次压缩，否则「标准格式」导出到 PC 版会读不出。MV 返回 null（不转码）。
     *
     * 只对**会被导出成标准存档名**的条目生效——`RpgSaveFormat.encodeMzPayload` 自身幂等，
     * 已是压缩流时原样返回，所以这里不再额外判断扩展名。
     */
    private fun exportPayloadEncoder(engine: EngineType, format: ExportFormat): ((ByteArray) -> ByteArray)? {
        if (format != ExportFormat.STANDARD || !RpgSaveFormat.needsPayloadTranscode(engine)) return null
        return { payload -> RpgSaveFormat.encodeMzPayload(payload) }
    }

    @Throws(IOException::class)
    suspend fun importFromZip(
        game: ScanGame,
        sourceUri: Uri,
        manualSelection: Boolean = false,
        expectedDirectory: File? = null,
        expectedRuntimeCapability: RuntimeSaveCapabilitySnapshot? = null,
        onDirectoryCommitted: (() -> Unit)? = null,
    ): Int {
        expectedRuntimeCapability?.let { requireRuntimeSaveIdentity(game, it) }
        if (game.engine == EngineType.SYSTEMNNN) {
            return withContext(Dispatchers.IO) {
                val temporary = createZipStaging(appContext.cacheDir)
                try {
                    extractZipWithMetadata(sourceUri, temporary)
                    val caller = currentCoroutineContext()
                    caller.ensureActive()
                    if (!NativeRuntimePack.ensure(appContext, NativeRuntimePack.PACK_SYSTEMNNN)) {
                        throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                    }
                    val replace: (SystemNnnSaveStore) -> Int = { store ->
                        store.access { store.replace(temporary, { caller.ensureActive() }) { onDirectoryCommitted?.invoke() } }
                    }
                    if (expectedDirectory == null) withManualSystemNnnSaveWrite(game, replace)
                    else withSystemNnnSaveTarget(game, expectedDirectory, replace)
                } finally {
                    deleteImportTree(temporary)
                }
            }
        }
        requireCmvsIdle(game.engine)
        if (manualSelection) {
            resolveSaveLocation(game).directory?.let(::checkedSyncDirectory)
        }
        if (game.engine == EngineType.ETHORNELL) return ethornellOperation(game) { store ->
            store.import {
                appContext.contentResolver.openInputStream(sourceUri)
                    ?: throw GameSaveException(SaveErrorCode.READ_IMPORT_ZIP)
            }
        }.also { onDirectoryCommitted?.invoke() }
        return synchronized(importLock) {
            // 锁序恒为 importLock → INTEROP_LOCK（sync 只取后者），无死锁环。
            synchronized(RpgSaveSyncState.INTEROP_LOCK) {
                if (manualSelection && RpgSaveFormat.isRpgWebEngine(game.engine)) {
                    val directory = expectedDirectory ?: syncSaveDirectory(game)
                    RpgSaveSyncState.forContext(appContext).withManualSelection(game.uri, directory) { onCommitted ->
                        importFromZipLocked(game, sourceUri, directory, expectedRuntimeCapability) {
                            onCommitted()
                            onDirectoryCommitted?.invoke()
                        }
                    }
                } else importFromZipLocked(game, sourceUri, expectedDirectory, expectedRuntimeCapability) { onDirectoryCommitted?.invoke() }
            }
        }
    }

    /** Completes excluded-resource recovery for an interrupted cloud version import, without importing again. */
    internal fun completePendingVersionImport(game: ScanGame, expectedDirectory: File? = null): Unit = synchronized(importLock) {
        synchronized(RpgSaveSyncState.INTEROP_LOCK) {
            val runtimeBefore = if (game.engine == EngineType.RUNTIME_MODULE) runtimeSaveCapability(game) else null
            val ownership = runtimeBefore?.let { runtimeTransactionOwnership(game, it).also { tx -> tx.begin() } }
            try {
            runtimeBefore?.let { requireRuntimeSaveIdentity(game, it) }
            if (game.engine == EngineType.SYSTEMNNN) {
                systemNnnStore(game, expectedDirectory).access {}
            } else {
                val destination = syncSaveDirectory(game)
                if (expectedDirectory != null && destination != checkedSyncDirectory(expectedDirectory)) {
                    throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                }
                val backup = File(destination.parentFile, destination.name + SaveImportTransaction.BACKUP_SUFFIX)
                checkedSyncDirectory(backup)
                runtimeBefore?.let { requireRuntimeSaveIdentity(game, it) }
                recoverImportBackup(game, destination, backup)
            }
            } finally {
                ownership?.completeIfClean()
            }
        }
    }

    private fun recoverImportBackup(game: ScanGame, destination: File, backup: File) {
        checkedSyncDirectory(destination)
        val transaction = SaveImportTransaction(destination, game.uri, physicalIdentity = requiresPhysicalSaveHandoff(game.engine))
        transaction.recoverBackup(backup,
            restoreCommitted = {
                if (restoresExcludedFromBackup(game.engine)) restoreExcludedFromBackup(backup, destination, game)
            },
            copyMissingResources = {
                if (restoresExcludedFromBackup(game.engine)) copyMissingExcluded(backup, destination, excludeFor(game), recoverableFor(game), destination)
            },
        )
    }

    private fun copyMissingExcluded(
        source: File, destination: File, exclude: (String) -> Boolean, recoverable: (String) -> Boolean, root: File,
    ) {
        SavePathSafety.requireSafeRoot(destination, root)
        source.listFiles()?.forEach { child ->
            if (java.nio.file.Files.isSymbolicLink(child.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            val target = File(destination, child.name)
            if (recoverable.skips(child)) {
                copyMissingImportResource(child, target, root) { name ->
                    name == SaveImportTransaction.MARKER || isTransientTmpName(name.lowercase(Locale.ROOT))
                }
            } else if (child.isDirectory && !exclude.skips(child)) {
                copyMissingExcluded(child, target, exclude.inside(child), recoverable.inside(child), root)
            }
        } ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
    }

    internal fun syncSaveDirectory(game: ScanGame): File {
        val location = resolveSaveLocation(game)
        val directory = location.directory ?: throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED)
        // 目录路径只用于标识，宿主建好并迁移之前不能读写。
        if (location.descriptionRes == R.string.save_location_host_not_ready) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        return checkedSyncDirectory(directory)
    }

    private fun checkedSyncDirectory(directory: File): File {
        val path = directory.absoluteFile.toPath()
        val ownRoots = listOfNotNull(appContext.filesDir, appContext.noBackupFilesDir, appContext.filesDir.parentFile)
        val anchor = ownRoots.filter { path.startsWith(it.absoluteFile.toPath()) }
            .maxByOrNull { it.absoluteFile.toPath().nameCount }
            ?: SaveStorageRoots.forContext(appContext).filter { path.startsWith(it.absoluteFile.toPath()) }
                .maxByOrNull { it.absoluteFile.toPath().nameCount }
        return SavePathSafety.requireSafeRoot(directory, anchor)
    }

    private fun deleteImportTree(directory: File): Boolean = try {
        SavePathSafety.deleteTreeNoFollow(directory)
        true
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: GameSaveException) {
        false
    }

    @Throws(IOException::class)
    private fun importFromZipLocked(
        game: ScanGame,
        sourceUri: Uri,
        expectedDirectory: File? = null,
        expectedRuntimeCapability: RuntimeSaveCapabilitySnapshot? = null,
        onDirectoryCommitted: () -> Unit = {},
    ): Int {
        val runtimeBefore = if (game.engine == EngineType.RUNTIME_MODULE) runtimeSaveCapability(game) else null
        expectedRuntimeCapability?.let { expected ->
            val actual = runtimeBefore ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            if (actual.modulePackageName != expected.modulePackageName ||
                actual.declarationFingerprint != expected.declarationFingerprint ||
                actual.location?.directory?.canonicalPath != expected.location?.directory?.canonicalPath) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
        }
        val pinnedRuntime = expectedRuntimeCapability ?: runtimeBefore
        val ownership = runtimeBefore?.let { runtimeTransactionOwnership(game, it).also { tx -> tx.begin() } }
        try {
        runtimeBefore?.let { requireRuntimeSaveIdentity(game, it) }
        val resolved = resolveSaveLocation(game).directory ?: throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED)
        val destination = if (expectedDirectory != null) {
            val expected = checkedSyncDirectory(expectedDirectory)
            if (checkedSyncDirectory(resolved) != expected) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            expected
        } else checkedSyncDirectory(resolved)
        val backup = File(destination.parentFile, destination.name + SaveImportTransaction.BACKUP_SUFFIX)
        SavePathSafety.requirePlainDirectoryEntry(backup)
        pinnedRuntime?.let { requireRuntimeSaveIdentity(game, it) }
        var temp: File? = null
        fun extractValidated(): File {
            val extracted = createZipStaging(appContext.cacheDir).also { temp = it }
            val extractedZip = extractZipWithMetadata(sourceUri, extracted)
            if (extractedZip.fileCount == 0) throw GameSaveException(SaveErrorCode.NO_FILES_IN_ZIP)
            return unwrapOuterDirs(extracted, game.engine, game.launchTarget, preserveRoot = extractedZip.preserveRoot)
        }
        try {
            // 这些引擎先验完整个包，再恢复上次中断的交换，被拒绝的包不会改动任何现有文件。
            val validated = if (restoresInterruptedImportOnLaunch(game.engine)) extractValidated() else null
            recoverImportBackup(game, destination, backup)
            val restoreExcluded: ((File, File) -> Unit)? = if (restoresExcludedFromBackup(game.engine)) {
                { previous, target -> restoreExcludedFromBackup(previous, target, game) }
            } else null
            return importSaveDirectory(destination, excludeFor(game), restoreExcluded,
                transaction = SaveImportTransaction(destination, game.uri, physicalIdentity = requiresPhysicalSaveHandoff(game.engine)),
                beforeCommit = { pinnedRuntime?.let { requireRuntimeSaveIdentity(game, it) } },
                onDirectoryCommitted = onDirectoryCommitted) {
                validated ?: extractValidated()
            }
        } finally {
            temp?.let(::deleteImportTree)
        }
        } finally {
            ownership?.completeIfClean()
        }
    }

    @Throws(IOException::class)
    suspend fun deleteSaves(game: ScanGame): Int {
        if (game.engine == EngineType.SYSTEMNNN) {
            return withManualSystemNnnSaveWrite(game) { store -> store.access { store.replace(null) } }
        }
        requireCmvsIdle(game.engine)
        if (game.engine == EngineType.ETHORNELL) return ethornellOperation(game) { it.delete() }
        val runtimeBefore = if (game.engine == EngineType.RUNTIME_MODULE) runtimeSaveCapability(game) else null
        val ownership = runtimeBefore?.let { runtimeTransactionOwnership(game, it).also { tx -> tx.begin() } }
        var deleted = false
        try {
        runtimeBefore?.let { requireRuntimeSaveIdentity(game, it) }
        val count = synchronized(RpgSaveSyncState.INTEROP_LOCK) {
            // 与存档互通同步互斥（H3）：删除与并发同步交错会产生半删状态
            val directory = syncSaveDirectory(game)
            val restoreExcluded: ((File, File) -> Unit)? = if (restoresExcludedFromBackup(game.engine)) {
                { backup, target -> restoreExcludedContents(backup, target, recoverableFor(game), rejectExisting = true) }
            } else null
            deleteSaveDirectory(directory, excludeFor(game), restoreExcluded)
        }
        runtimeBefore?.let { requireRuntimeSaveIdentity(game, it) }
        deleted = true
        return count
        } finally {
            if (deleted) ownership?.completeAfterDelete() else ownership?.completeIfClean()
        }
    }

    /**
     * 应用私有的独立存档目录。只按路径映射推导，游戏目录已不存在时也能得到；
     * 不看当前是否启用独立存档。存档在游戏目录内或由外置宿主保管的引擎返回 null。
     */
    internal fun appManagedSaveDirectory(game: ScanGame): File? {
        if (game.engine == EngineType.CMVS) return CmvsPaths.userDataDir(appContext.filesDir, game.uri)
        if (game.engine !in SCOPED_SAVE_ENGINES) return null
        val root = GamePathUtils.resolveLocalPath(appContext, game.uri)?.takeIf { it.startsWith('/') } ?: return null
        return appManagedSaveDirectory(game, root)
    }

    private fun appManagedSaveDirectory(game: ScanGame, root: String): File? {
        // 镜像模式下这里也只指向镜像内的 savedata，不含资源镜像。
        if (game.engine == EngineType.KIRIKIRI) return KrSaveDirectories.location(appContext, game, root, isolated = true)
        val external = appContext.getExternalFilesDir(null) ?: return null
        return when (game.engine) {
            EngineType.ONS -> File(File(external, "save"), File(root).name)
            EngineType.XSYS35 -> Xs35Paths.scopedSaveDir(external, root)
            EngineType.XSYS4 -> Xs4Paths.scopedSaveDir(external, root)
            EngineType.TYRANO,
            EngineType.RPG_MV,
            EngineType.RPG_MZ -> File(File(File(external, "save"), "tyrano"), GamePathUtils.safeSaveName(root))
            else -> null
        }
    }

    /**
     * 处理当前生效的应用内存档目录：默认删除，传入 [retire] 时改为交给调用方保管（游戏移出库、档案仍保留）。
     * 旧独立目录、镜像父目录及其它根继续保留，避免在当前目录的门禁内动到另一个入口正在使用的数据；
     * 不触碰游戏目录内的文件。
     */
    fun cleanupAppData(game: ScanGame) = cleanupAppData(game, resolveSaveLocation(game).directory)

    internal fun cleanupAppData(
        game: ScanGame,
        expectedDirectory: File?,
        retire: ((directory: File, siblings: List<File>) -> Unit)? = null,
    ) {
        if (RuntimeModuleBindings.builtInSystemNnn(game).engine == EngineType.SYSTEMNNN) {
            // Copy reclamation is queued with library removal and runs once it is durable.
            return
        }
        if (game.engine == EngineType.ETHORNELL) {
            // Removing a library entry must retain saves in the game's own directory.
            // Retain the legacy migration source as well; an unavailable volume may return.
            return
        }
        if (game.engine == EngineType.RUNTIME_MODULE) return
        if (game.engine == EngineType.CMVS) {
            if (CmvsLaunchFiles.isRunning(appContext)) return
            if (retire != null) {
                // filesDir 在应用进程内可能经过符号链接（/data/user/0），同级备份的安全校验只接受规范路径。
                val directory = CmvsPaths.userDataDir(appContext.filesDir.canonicalFile, game.uri)
                retire(directory, transactionSiblings(directory))
                return
            }
            try {
                deleteSaveDirectory(
                    CmvsPaths.userDataDir(appContext.filesDir, game.uri),
                    excludeFor(EngineType.CMVS),
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                // Best effort: private CMVS tree only.
            } catch (_: SecurityException) {
            }
            return
        }
        // 块体（审查跟进 #2）：表达式体 + 内部 return 会触发 KTLC-288 前向兼容告警，
        // Kotlin 2.5 起将变为错误
        val failures = ArrayList<Exception>()
        fun cleanup(action: () -> Unit) {
            try {
                action()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failures += failure
            }
        }
        synchronized(RpgSaveSyncState.INTEROP_LOCK) {
            val currentDirectory = resolveSaveLocation(game).directory
            if (currentDirectory?.canonicalPath != expectedDirectory?.canonicalPath) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
            val guardedDirectory = currentDirectory?.let(::checkedSyncDirectory)
            // 与存档互通同步互斥（H3）：删除独立存档目录与并发同步交错会让同步复制进一个
            // 正被删除的目录。clear/remove 内部同锁，可重入。
            // 存档互通残留必须先清：同步清单（区分「新建」与「已删除」）与待回写登记都以 game.uri
            // 为键。若随游戏删除留下旧清单，同一 uri 的游戏被重新添加后，标准侧存档会被误判为
            // 「Tyranor 侧已删除」而移入 deleted/；待回写记录则会在下次前台时指向已删除的游戏。
            cleanup { RpgSaveSyncState.forContext(appContext).clear(game.uri) }
            cleanup { RpgSavePendingStore.remove(appContext, game.uri) }
            val root = resolveGameDirectory(game) ?: return@synchronized
            // 独立存档关闭时存档在游戏目录内，与候选目录不符，按规范不触碰。
            val candidate = appManagedSaveDirectory(game, root) ?: return@synchronized
            val appRoots = listOfNotNull(appContext.filesDir.parentFile, appContext.getExternalFilesDir(null))
            cleanup {
                // The resolved save directory can be inside a KRKR mirror root. Only that
                // directory is fenced; deleting its parent would also remove unfenced data.
                val target = appDataCleanupTarget(guardedDirectory, candidate, appRoots) ?: return@cleanup
                if (retire != null) {
                    retire(target, transactionSiblings(target))
                } else {
                    SavePathSafety.deleteTreeNoFollow(target)
                    transactionSiblings(target).forEach(SavePathSafety::deleteTreeNoFollow)
                }
            }
        }
        if (failures.isNotEmpty()) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = failures.first()).also { result ->
                failures.drop(1).forEach(result::addSuppressed)
            }
        }
    }

    private fun ethornellStore(game: ScanGame, checkCancelled: () -> Unit = {}): EthornellSaveStore {
        val root = resolveGameDirectory(game)?.let(::File)
            ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        return EthornellSaveStore(appContext.filesDir, game.uri, root, checkCancelled = checkCancelled)
    }

    /** CMVS 运行中由引擎独占 `.cmvs-system.lock` 并持续写槽位；手动覆盖/导出/删除必须先停引擎。 */
    private fun requireCmvsIdle(engine: EngineType) {
        if (engine == EngineType.CMVS && CmvsLaunchFiles.isRunning(appContext)) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_IN_USE)
        }
    }

    private suspend fun <T> ethornellOperation(game: ScanGame, block: (EthornellSaveStore) -> T): T =
        EthornellOperationGate.exclusive {
            if (!EthornellSaveCapability.available) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
            val coroutine = kotlinx.coroutines.currentCoroutineContext()
            try {
                EthornellOperationGate.requireIdle(appContext)
                block(ethornellStore(game, checkCancelled = {
                    coroutine.ensureActive()
                }))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (typed: GameSaveException) {
                throw typed
            } catch (error: IOException) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = error)
            } catch (error: SecurityException) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = error)
            }
        }

    // Manual operations do not have a pinned directory yet. Exclude WebDAV writes
    // through version bookkeeping, then resolve the target under the import lock.
    private suspend fun <T> withManualSystemNnnSaveWrite(game: ScanGame, operation: (SystemNnnSaveStore) -> T): T =
        SaveSyncLocks.mutation {
            withSystemNnnSaveTarget(game, null) { store ->
                SaveSyncRuntime.requireLaunchAvailable(appContext, SaveSyncRuntime.activeKey(appContext, game))
                operation(store)
            }
        }

    private fun <T> withSystemNnnSaveTarget(
        game: ScanGame,
        expectedDirectory: File?,
        operation: (SystemNnnSaveStore) -> T,
    ): T = withSystemNnnSourceLock(game) { operation(systemNnnStore(game, expectedDirectory)) }

    private fun <T> withSystemNnnSourceLock(game: ScanGame, operation: () -> T): T = try {
        val sourceId = SystemNnnGameDirectory.sourceIdentity(game.uri)
        if (sourceId == null) {
            operation()
        } else {
            SystemNnnCopyStore.withImportLock(appContext, sourceId) { operation() }
        }
    } catch (failure: GameSaveException) {
        throw failure
    } catch (failure: SaveSyncException) {
        throw failure
    } catch (failure: SystemNnnCopyStore.Failure) {
        val code = if (failure.reason == SystemNnnCopyStore.Reason.BUSY) SaveErrorCode.ENGINE_RUNNING
        else SaveErrorCode.SAVE_DIR_UNAVAILABLE
        throw GameSaveException(code, cause = failure)
    } catch (failure: IOException) {
        throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = failure)
    } catch (failure: SecurityException) {
        throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = failure)
    }

    private fun systemNnnStore(game: ScanGame, expectedDirectory: File? = null): SystemNnnSaveStore {
        val root = SystemNnnGameDirectory.accessible(appContext, game.uri)
            ?: throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED)
        val directory = try {
            SystemNnnHost.saveDirectory(appContext, root)
        } catch (failure: IOException) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = failure)
        } catch (failure: SecurityException) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = failure)
        }
        if (expectedDirectory != null && checkedSyncDirectory(directory) != checkedSyncDirectory(expectedDirectory)) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        return SystemNnnSaveStore(root, directory, validateSnapshot = { stage, _, existing, checkCancelled ->
            SystemNnnHost.validateStagedSaveSnapshot(appContext, root, stage, existing, checkCancelled)
        })
    }

    internal fun recoverSystemNnnSavesForLaunch(game: ScanGame) = systemNnnStore(game).recoverForLaunch()

    internal fun hasImportedSystemNnnResources(game: ScanGame): Boolean =
        game.engine == EngineType.SYSTEMNNN && runCatching {
            SystemNnnGameDirectory.committed(appContext, game.uri)
                ?.let(SystemNnnCopyStore::hasImportedResources) == true
        }.getOrDefault(false)

    internal suspend fun clearImportedSystemNnnResources(game: ScanGame): Boolean {
        if (game.engine != EngineType.SYSTEMNNN) return false
        val sourceId = SystemNnnGameDirectory.sourceIdentity(game.uri)
            ?: throw GameSaveException(SaveErrorCode.RESOLVE_SAVE_DIR_FAILED)
        val key = SaveSyncRuntime.activeKey(appContext, game)
        val coroutine = currentCoroutineContext()
        return SaveSyncLocks.active(key) {
            SaveSyncLocks.mutation(key) {
                if (SaveSyncRuntime.activeKey(appContext, game) != key) {
                    throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                }
                coroutine.ensureActive()
                if (SaveSyncRuntime.isGameRunning(appContext, game)) throw GameSaveException(SaveErrorCode.ENGINE_RUNNING)
                evictSystemNnnResources(sourceId)
            }
        }
    }

    internal data class SystemNnnResourceCleanup(
        val cleared: Int,
        val failed: Int,
    )

    /** Retry durable requests without letting a live library alias lose its copy. */
    internal suspend fun drainSystemNnnCleanupQueue(uri: String? = null): SystemNnnResourceCleanup =
        withContext(Dispatchers.IO) {
            val queue = SystemNnnCleanupQueue.open(appContext)
            var cleared = 0
            var failed = 0
            for (target in queue.pending()) {
                if (uri != null && target.uri != uri) continue
                ensureActive()
                try {
                    val sourceId = SystemNnnGameDirectory.sourceIdentity(target.uri)
                    if (sourceId == null) {
                        queue.complete(target)
                        continue
                    }
                    val result = clearQueuedSystemNnnResources(queue, target, sourceId)
                    if (result == null) {
                        failed++
                        continue
                    }
                    if (result) cleared++
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    failed++
                    android.util.Log.w("GameSaveManager", "Could not clear SystemNNN copy resources", failure)
                }
            }
            SystemNnnResourceCleanup(cleared, failed)
        }

    private suspend fun clearQueuedSystemNnnResources(
        queue: SystemNnnCleanupQueue,
        target: SystemNnnCleanupQueue.Target,
        sourceId: String,
    ): Boolean? =
        SaveSyncLocks.versions(target.uri) {
            val game = ScanGame(target.uri, target.uri, EngineType.SYSTEMNNN, EngineScanner.LAUNCH_TARGET_GAME_DIR)
            val key = SaveSyncRuntime.activeKey(appContext, game)
            val coroutine = currentCoroutineContext()
            SaveSyncLocks.active(key) {
                // A retire marker switches directory authority, so exclude mutations of either directory.
                SaveSyncLocks.mutation {
                    if (SaveSyncRuntime.activeKey(appContext, game) != key) {
                        throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                    }
                    val running = SaveSyncRuntime.isGameRunning(appContext, game)
                    GameLibraryFacade.evictUnusedSystemNnnCopy(appContext, sourceId) {
                        coroutine.ensureActive()
                        if (target !in queue.pending()) return@evictUnusedSystemNnnCopy false
                        val cleared = if (SystemNnnCopyStore.activeRoot(appContext, sourceId) != null) {
                            if (running) throw GameSaveException(SaveErrorCode.ENGINE_RUNNING)
                            if (target.retireCopy) {
                                if (key == game.uri) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                                SaveSyncService(appContext).requireSaveDirectoryRetirementAvailable(game, key)
                            }
                            evictSystemNnnResources(sourceId, target.retireCopy)
                        } else {
                            false
                        }
                        queue.complete(target)
                        cleared
                    }
                }
            }
        }

    private fun evictSystemNnnResources(sourceId: String, retireCopy: Boolean = false): Boolean = try {
        SystemNnnCopyStore.clearResources(appContext, sourceId, retireCopy)
    } catch (failure: SystemNnnHost.SaveBusyException) {
        throw GameSaveException(SaveErrorCode.ENGINE_RUNNING, cause = failure)
    } catch (failure: GameSaveException) {
        throw failure
    } catch (failure: SystemNnnCopyStore.Failure) {
        val code = if (failure.reason == SystemNnnCopyStore.Reason.BUSY) SaveErrorCode.ENGINE_RUNNING
        else SaveErrorCode.SAVE_DIR_UNAVAILABLE
        throw GameSaveException(code, cause = failure)
    } catch (failure: IOException) {
        throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = failure)
    } catch (failure: SecurityException) {
        throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = failure)
    }

    internal fun <T> withSystemNnnSaveFiles(game: ScanGame, expectedDirectory: File?, use: (List<File>) -> T): T =
        withSystemNnnSaveTarget(game, expectedDirectory) { store ->
            store.access { use(store.files().values.toList()) }
        }

    private fun resolveGameDirectory(game: ScanGame): String? {
        if (game.engine == EngineType.SYSTEMNNN) return SystemNnnGameDirectory.accessible(appContext, game.uri)?.absolutePath
        if (requiresPhysicalSaveHandoff(game.engine) || game.engine == EngineType.QLIE) {
            return GamePathUtils.resolveMajiroDirectory(appContext, game.uri)
        }
        return GamePathUtils.resolveLocalDirectory(appContext, game.uri, allowSafOnly = game.engine == EngineType.KIRIKIRI)
    }

    @Throws(IOException::class)
    private fun extractZipWithMetadata(sourceUri: Uri, destination: File): ExtractedZip {
        val input = appContext.contentResolver.openInputStream(sourceUri)
            ?: throw GameSaveException(SaveErrorCode.READ_IMPORT_ZIP)
        return extractZipWithMetadata(input, destination)
    }

    /**
     * 把备份目录中不参与导入的 Artemis 引擎资源（system/、*.pfs 等）逐个 rename 回目标目录；
     * 按相对路径递归遍历，嵌套资源如 foo/data.pfs 亦能恢复（copyDirectoryContents 每层均过滤）。
     * 任一失败先把已移回的资源搬回备份、保留备份再抛出，保证任何时刻备份都保有完整的引擎资源副本。
     * 备份本身的删除/停靠统一由 [importSaveDirectory] 决策（审查第十轮 #1/#11）：
     * 这里不再清理，避免在 backupConsumed 判定前销毁可保留的旧存档。
     */
    @Throws(IOException::class)
    private fun restoreExcludedFromBackup(backup: File, destination: File, game: ScanGame) {
        val engine = game.engine
        if (keepsHostEntries(engine)) {
            return restoreExcludedContents(backup, destination, recoverableFor(game), rejectExisting = true)
        }
        val moved = mutableListOf<Pair<File, File>>()
        try {
            fun restoreRecursive(currentBackup: File, currentDest: File) {
                SavePathSafety.requireSafeRoot(currentDest, destination)
                val children = currentBackup.listFiles() ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                children.forEach { child ->
                    if (java.nio.file.Files.isSymbolicLink(child.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                    if (recoverableImportResource(engine, child.name)) {
                        val target = File(currentDest, child.name)
                        target.parentFile?.let { if (!it.exists() && !it.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR_NAMED, detail = child.name) }
                        if (!child.renameTo(target)) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR_NAMED, detail = child.name)
                        moved += child to target
                    } else if (child.isDirectory && !excludeFor(engine)(child.name)) {
                        val subDest = File(currentDest, child.name)
                        restoreRecursive(child, subDest)
                    }
                }
            }
            restoreRecursive(backup, destination)
        } catch (t: Throwable) {
            moved.forEach { (backupFile, destinationFile) ->
                if (!destinationFile.renameTo(backupFile)) {
                    t.addSuppressed(GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, detail = destinationFile.path))
                }
            }
            if (t is kotlinx.coroutines.CancellationException) throw t
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = t)
        }
    }

    private fun excludeFor(game: ScanGame): (String) -> Boolean =
        HostSaveFilter.of(game.engine, game.launchTarget) ?: excludeFor(game.engine)

    /** 导入或清空时要从备份移回的文件。 */
    private fun recoverableFor(game: ScanGame): (String) -> Boolean =
        HostSaveFilter.of(game.engine, game.launchTarget)?.recoverable()
            ?: { name -> recoverableImportResource(game.engine, name) }

    /** ShiinaRio、MAGES. 和 Minori 还要看相对位置，由 [HostSaveFilter] 判断。 */
    private fun excludeFor(engine: EngineType): (String) -> Boolean = { name ->
        val lower = name.lowercase(Locale.ROOT)
        // MV/MZ 的语义目录名：original/（转化/同步留底）、deleted/（互通删除归置），
        // 不参与列表计数/导出/导入/删除
        lower == SaveImportTransaction.MARKER ||
            (RpgSaveFormat.isRpgWebEngine(engine) &&
                (lower == RpgSaveFormat.ORIGINAL_DIR || lower == RpgSaveSync.DELETED_DIR)) ||
            isTransientTmpName(lower) ||
            isMajiroTemporary(engine, lower) ||
            (engine == EngineType.AGE && isAgeHostEntry(name)) ||
            (engine == EngineType.ARTEMIS && isArtemisResourceName(name)) ||
            // AVG32/UK2 存档目录即游戏根：白名单之外的文件（含游戏资源）一律排除，
            // 导入交换后由 restoresExcludedFromBackup 从备份移回。
            (engine == EngineType.AVG32 && lower != AVG32_SAVE_FILE_NAME) ||
            (engine == EngineType.UK2 && !UK2_SAVE_NAME_RE.matches(lower)) ||
            (engine == EngineType.CMVS &&
                (lower == ".cmvs-system.lock" ||
                    (lower.startsWith(".cmvs-system-") && lower.endsWith(".tmp"))))
    }

    private fun recoverableImportResource(engine: EngineType, name: String): Boolean =
        name != SaveImportTransaction.MARKER && !isTransientTmpName(name.lowercase(Locale.ROOT)) && excludeFor(engine)(name)

    /** AVG32 默认存档文件名（`#SAVEFILE` 自定义名暂不识别）。 */
    private val AVG32_SAVE_FILE_NAME = "save.ini"

    /** UK2 存档文件名：引擎落盘为 `<根>/FLAGnn.DAT`（内部名 `flagNN.dat1` 经虚拟扩展名映射）。 */
    private val UK2_SAVE_NAME_RE = Regex("""^flag\d{2}\.dat$""")

    /**
     * 导入交换后需要从备份移回「被排除项」的引擎：Artemis 引擎资源、AVG32/UK2 的游戏文件
     * （两者存档目录即游戏根）、AGE、ShiinaRio、MAGES. 和 Minori 的宿主文件、MV/MZ 的 `original/` 与 `deleted/` 语义目录。
     */
    private fun restoresExcludedFromBackup(engine: EngineType): Boolean =
        engine == EngineType.ARTEMIS ||
            keepsHostEntries(engine) ||
            engine == EngineType.AVG32 ||
            engine == EngineType.UK2 ||
            RpgSaveFormat.isRpgWebEngine(engine)

    private fun keepsHostEntries(engine: EngineType): Boolean =
        engine == EngineType.AGE || engine == EngineType.SHIINARIO ||
            engine == EngineType.IMPACTO || engine == EngineType.MINORI

    private fun isArtemisResourceName(name: String?): Boolean {
        val normalized = name?.trim()?.lowercase(Locale.ROOT) ?: return false
        return normalized == "system" || normalized == "movie" ||
            normalized == "artemisengine.exe" || normalized == "system.ini" ||
            normalized.startsWith("root.pfs") || normalized.endsWith(".pfs") ||
            normalized.endsWith(".xp3") || normalized.endsWith(".arc") ||
            normalized.endsWith(".pak") || normalized.endsWith(".dat.arc")
    }

    companion object {
        /**
         * 同步/转化的半成品临时文件（`<名>.sync_tmp.<nano>` / `<名>.fmt_tmp.<nano>`），不参与列表/导出/导入。
         * 仅当标记后跟纯数字后缀（System.nanoTime 形态）才判定为临时文件，避免误伤名称中
         * 恰好包含这些子串的合法存档（审查意见：导入时被跳过的合法文件会随目录交换丢失）。
         */
        internal fun isTransientTmpName(lower: String): Boolean =
            isImportRecoveryTemporary(lower) || listOf(".sync_tmp.", ".fmt_tmp.").any { marker ->
                val suffix = lower.substringAfterLast(marker, "")
                suffix.isNotEmpty() && suffix.all(Char::isDigit)
            }

        /** 独立存档按游戏目录名或 URI 放在应用私有目录的引擎；CMVS 不依赖游戏目录，单独处理。 */
        private val SCOPED_SAVE_ENGINES = setOf(
            EngineType.KIRIKIRI, EngineType.ONS, EngineType.XSYS35, EngineType.XSYS4,
            EngineType.TYRANO, EngineType.RPG_MV, EngineType.RPG_MZ,
        )

        /** 独立存档放在外部应用目录的引擎；外部存储不可用时暂时定位不到，不等于没有存档。 */
        internal fun keepsSavesInExternalFiles(engine: EngineType): Boolean =
            engine in SCOPED_SAVE_ENGINES && engine != EngineType.KIRIKIRI

        internal fun isMajiroTemporary(engine: EngineType, lower: String): Boolean =
            engine == EngineType.MAJIRO && lower.startsWith('.') && lower.endsWith(".tmp")

        /** Only the admitted active directory may be deleted, never an inactive sibling/root. */
        internal fun appDataCleanupTarget(guardedDirectory: File?, candidate: File, appRoots: List<File>): File? {
            val guarded = guardedDirectory?.canonicalFile ?: return null
            val path = guarded.toPath()
            if (!path.startsWith(candidate.canonicalFile.toPath())) return null
            return guarded.takeIf {
                appRoots.any { root ->
                    val rootPath = root.canonicalFile.toPath()
                    path != rootPath && path.startsWith(rootPath)
                }
            }
        }

        internal fun supportsFileSaves(engine: EngineType, sdkInt: Int = Build.VERSION.SDK_INT): Boolean = when (engine) {
            EngineType.RENPY -> sdkInt >= Build.VERSION_CODES.R
            EngineType.KIRIKIRI, EngineType.ONS, EngineType.TYRANO, EngineType.RPG_MV, EngineType.RPG_MZ,
            EngineType.ARTEMIS, EngineType.SIGLUS, EngineType.REALLIVE, EngineType.AVG32, EngineType.UK2,
            EngineType.FVP, EngineType.XSYS35, EngineType.XSYS4, EngineType.YURIS, EngineType.ETHORNELL,
            EngineType.CMVS, EngineType.SYSTEMNNN, EngineType.EASYRPG, EngineType.AGE, EngineType.SHIINARIO, EngineType.MAJIRO, EngineType.SOFTPAL,
            EngineType.IMPACTO, EngineType.MINORI, EngineType.QLIE -> true
            else -> false
        }

        // SAVEPATH 相对 REGFILEPATH 的尾段由游戏决定。保留 ome-data 下的相对路径，
        // 解析时不创建目录，首次启动的旧档迁移由 AGE 宿主负责。
        internal fun ageSaveLocation(gameRoot: File?, checkRoot: (File) -> File): SaveLocation =
            externalHostSaveLocation(gameRoot, "ome-data", AgeExternalEngineModule::isValidGameDirectory, checkRoot)

        // scn 下第一层是宿主解析的方案名。保留完整层级，不依赖当前启动目标或已安装的目录表。
        internal fun shiinaRioSaveLocation(gameRoot: File?, checkRoot: (File) -> File): SaveLocation =
            externalHostSaveLocation(
                gameRoot, ShiinaRioHostContract.LEGACY_SAVE_DIRECTORY,
                ShiinaRioExternalEngineModule::isValidGameDirectory, checkRoot,
            ) { root, legacy ->
                // 只看宿主写下的标记，不看宿主版本：没有标记时旧位置仍有效，宿主下次启动会再迁移。
                namesIgnoringCase(root, "savedata")
                    .filter { File(root, it).isDirectory }
                    .mapNotNull { savedata ->
                        namesIgnoringCase(File(root, savedata), ShiinaRioHostContract.SAVE_HOST_DIRECTORY)
                            .firstOrNull()?.let { "$savedata/$it" }
                    }
                    .firstOrNull { hasMigrationMarker(File(root, it)) }
                    ?.let { "$it/scn" } ?: legacy
            }

        private fun hasMigrationMarker(hostDirectory: File): Boolean {
            if (!hostDirectory.isDirectory) return false
            val marker = File(hostDirectory, ShiinaRioHostContract.SAVE_MIGRATION_MARKER).toPath()
            if (Files.notExists(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false
            // 标记存在但不是普通文件时无法判断有效位置，按不可用处理。
            if (!Files.isRegularFile(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw IOException()
            return true
        }

        /** 完全一致的名称优先，其余按名称排序，与 Majiro、Minori 宿主的选择一致。 */
        private fun namesIgnoringCase(parent: File, name: String): List<String> =
            (parent.list() ?: throw IOException()).filter { it.equals(name, ignoreCase = true) }
                .sortedWith(compareBy({ it != name }, { it }))

        // 宿主按固定名称打开，子目录名就是 profile，即库条目的启动目标。
        internal fun impactoSaveLocation(
            gameRoot: File?,
            profile: String,
            gameUri: String,
            checkRoot: (File) -> File,
        ): SaveLocation {
            if (!IMPACTO_PROFILE_RE.matches(profile)) {
                return SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
            }
            return hostCreatedSaveLocation(externalHostSaveLocation(
                gameRoot, "savedata/MAGES/$profile", { File(it).isAbsolute }, checkRoot,
            ), gameUri)
        }

        internal fun minoriSaveLocation(gameRoot: File?, gameUri: String, checkRoot: (File) -> File): SaveLocation =
            hostCreatedSaveLocation(externalHostSaveLocation(
                gameRoot, "savedata/Minori", MinoriExternalEngineModule::isValidGameDirectory, checkRoot,
            ) { root, _ ->
                val savedata = namesIgnoringCase(root, "savedata").firstOrNull() ?: "savedata"
                val parent = File(root, savedata)
                "$savedata/${if (parent.isDirectory) saveDirectoryName(parent, "Minori", gameUri) else "Minori"}"
            }, gameUri)

        /**
         * 旧宿主的存档在其私有目录，新宿主先建好游戏内目录再迁移。目录不存在或留有迁移临时文件时，
         * 只返回路径作标识，不允许读写，避免抢在迁移前写入。导入交换中断时备份能证明目录曾经存在。
         */
        private fun hostCreatedSaveLocation(location: SaveLocation, gameUri: String): SaveLocation {
            val directory = location.directory ?: return location
            val ready = try {
                if (directory.isDirectory) {
                    // MAGES. 的部分 profile 把存档放在下一级，迁移临时文件也在那里。
                    (directory.listFiles() ?: throw IOException()).none { child ->
                        isUnfinishedHostMigration(child.name) || (child.isDirectory &&
                            (child.list() ?: throw IOException()).any(::isUnfinishedHostMigration))
                    }
                } else SaveImportTransaction(directory, gameUri).hasPendingBackup()
            } catch (_: IOException) {
                return SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
            } catch (_: SecurityException) {
                return SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
            }
            return if (ready) location else location.copy(
                descriptionRes = R.string.save_location_host_not_ready, available = false,
            )
        }

        private val IMPACTO_PROFILE_RE = Regex("[A-Za-z0-9][A-Za-z0-9_-]*")
        private val IMPACTO_CONFLICT_COPY_RE = Regex(""".+\.private-[0-9a-f]{8}""")
        private val IMPACTO_WRITE_PROBE_RE = Regex("""\.tyn-migrate-\d+\.tmp""")

        /** MAGES. 的可写性探测文件不代表迁移未完成，宿主也不会清理残留的探测文件。 */
        internal fun isUnfinishedHostMigration(name: String): Boolean =
            name.endsWith(".tmp") && !IMPACTO_WRITE_PROBE_RE.matches(name) &&
                (name.startsWith(".tyn-migrate-") || name.endsWith(".tyn-migrate.tmp"))

        /** 迁移冲突副本、调试命令和临时文件留在原处，不当作当前存档。 */
        internal fun isImpactoHostEntry(name: String): Boolean = name.lowercase(Locale.ROOT).let {
            it == "debug-cmd.txt" || it.endsWith(".tmp") || IMPACTO_CONFLICT_COPY_RE.matches(it)
        }

        /** `backup/` 是宿主合并暂存存档时留下的冲突副本。 */
        internal fun isMinoriHostEntry(name: String): Boolean = name.lowercase(Locale.ROOT).let {
            it == "backup" || it.endsWith(".tmp")
        }

        internal fun majiroSaveLocation(gameRoot: File?, gameUri: String, checkRoot: (File) -> File): SaveLocation =
            externalHostSaveLocation(
                gameRoot, "savedata", MajiroExternalEngineModule::isValidGameDirectory, checkRoot,
            ) { root, name -> saveDirectoryName(root, name, gameUri) }

        private fun saveDirectoryName(parent: File, name: String, gameUri: String): String {
            val names = parent.list() ?: throw IOException()
            // 先把交换中的原目录纳入宿主的排序，避免次选目录在备份期间抢占。
            val pending = SaveImportTransaction.pendingDirectoryName(parent, names, name, gameUri)
            val candidates = names.filter { it.equals(name, ignoreCase = true) } + listOfNotNull(pending)
            val selected = if (name in candidates) name else candidates.minOrNull() ?: name
            if (pending != null && pending != selected) throw IOException()
            return selected
        }

        internal fun isShiinaRioHostEntry(name: String): Boolean = when (val lower = name.lowercase(Locale.ROOT)) {
            "engine.log", "crash.log", "perf.log" -> true
            else -> lower.startsWith(".migrate-") && lower.endsWith(".tmp")
        }

        private fun externalHostSaveLocation(
            gameRoot: File?,
            relativeDirectory: String,
            validGameDirectory: (String) -> Boolean,
            checkRoot: (File) -> File,
            resolveName: (File, String) -> String = { _, name -> name },
        ): SaveLocation {
            if (gameRoot == null || !validGameDirectory(gameRoot.path)) {
                return SaveLocation(null, R.string.save_error_resolve_game_dir, false)
            }
            return try {
                val root = checkRoot(gameRoot)
                val name = resolveName(root, relativeDirectory)
                val data = SavePathSafety.requireSafeRoot(File(root, name), root)
                if (!root.isDirectory || !root.canRead() || !root.canExecute() ||
                    (data.exists() && (!data.canRead() || !data.canExecute()))) {
                    SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
                } else SaveLocation(data, R.string.save_location_engine_game_dir, true)
            } catch (_: IOException) {
                SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
            } catch (_: SecurityException) {
                SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
            }
        }

        // 保留宿主配置和 Mod，避免泄露启动路径、跨设备覆盖手柄设置或导入脚本。
        // .ome-recovery 必须和存档一起切换、删除，否则宿主可能恢复已经删除的进度。
        internal fun isAgeHostEntry(name: String): Boolean = when (val lower = name.lowercase(Locale.ROOT)) {
            "tyn-launch.json", "run.lock", "diagnostics", "mods", "profile.toml",
            "android-overlay.json", "sys4reg.ini", "sys4reg.ini.\$tmp", "machine.toml", "\$\$save.dat", "\$\$rt.dat" -> true
            else -> lower.endsWith(".tmp") || ".pending-" in lower || ".restore-" in lower
        }

        internal fun easyRpgSaveLocation(gameRoot: File?): SaveLocation = when (gameRoot) {
            null -> SaveLocation(null, R.string.save_error_resolve_game_dir, false)
            else -> SaveLocation(File(gameRoot, "saves"), R.string.save_location_engine_game_dir, true)
        }

        internal fun usesStrictSavePaths(engine: EngineType, strict: Boolean = false): Boolean =
            strict || engine == EngineType.RUNTIME_MODULE ||
                engine == EngineType.QLIE || migratesSavesOnExternalLaunch(engine)

        internal fun qlieSaveLocation(
            gameRoot: File?,
            externalSaveRedirect: Boolean,
            gameUri: String = "",
            checkRoot: (File) -> File = { SavePathSafety.requireSafeRoot(it) },
            validateRoot: (String) -> Boolean = { File(it).isAbsolute },
        ): SaveLocation {
            if (!externalSaveRedirect) {
                return SaveLocation(null, R.string.save_location_engine_no_file_interface, false)
            }
            if (gameRoot == null || !validateRoot(gameRoot.path)) {
                return SaveLocation(null, R.string.save_error_resolve_game_dir, false)
            }
            val (root, saveDir) = try {
                val checkedRoot = checkRoot(gameRoot)
                if (!validateRoot(checkedRoot.path)) {
                    return SaveLocation(null, R.string.save_error_resolve_game_dir, false)
                }
                val selectedName = if (checkedRoot.isDirectory) {
                    saveDirectoryName(checkedRoot, "SaveData", gameUri)
                } else {
                    "SaveData"
                }
                val candidate = File(checkedRoot, selectedName)
                if (candidate.exists() && !Files.isSymbolicLink(candidate.toPath()) && !candidate.isDirectory) {
                    return SaveLocation(null, R.string.save_location_engine_no_file_interface, false)
                }
                checkedRoot to SavePathSafety.requireSafeRoot(candidate, checkedRoot)
            } catch (_: IOException) {
                return SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
            } catch (_: GameSaveException) {
                return SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
            } catch (_: SecurityException) {
                return SaveLocation(null, R.string.save_error_save_dir_unavailable, false)
            }
            val writable = root.isDirectory && root.canRead() && root.canExecute() && root.canWrite() &&
                (!saveDir.exists() || (saveDir.isDirectory && saveDir.canRead() && saveDir.canExecute() && saveDir.canWrite()))
            return SaveLocation(saveDir, R.string.save_location_engine_game_dir, writable)
        }

        /**
         * SoftPAL（sena-rs）存档位置：上游无 save-root ABI，固定 `<游戏根>/save`；
         * 游戏根和已有的存档目录均须可写，启动前置复用此判断。
         * 不创建目录——首次启动由引擎自行落盘，管理页只读解析。
         */
        internal fun softpalSaveLocation(gameRoot: File?): SaveLocation = when (gameRoot) {
            null -> SaveLocation(null, R.string.save_error_resolve_game_dir, false)
            else -> {
                val saveDir = File(gameRoot, "save")
                val writableSaveDir = !saveDir.exists() || (saveDir.isDirectory && saveDir.canWrite())
                SaveLocation(
                    saveDir,
                    R.string.save_location_engine_game_dir,
                    gameRoot.isDirectory && gameRoot.canWrite() && writableSaveDir,
                )
            }
        }

        internal fun renpySaveLocation(gameRoot: File?, sdkInt: Int): SaveLocation = when {
            !supportsFileSaves(EngineType.RENPY, sdkInt) ->
                SaveLocation(null, R.string.save_location_engine_no_file_interface, false)
            gameRoot == null -> SaveLocation(null, R.string.save_error_resolve_game_dir, false)
            else -> SaveLocation(File(gameRoot, "saves"), R.string.save_location_engine_game_dir, true)
        }

        /** Restore resources before deleting any saves or transaction recovery copies. */
        internal fun deleteSaveDirectory(
            directory: File,
            exclude: (String) -> Boolean,
            restoreExcluded: ((File, File) -> Unit)? = null,
        ): Int {
            SavePathSafety.requireSafeRoot(directory)
            val siblings = transactionSiblings(directory)
            // A failed import may leave the only game assets in any recovery slot.
            // A collision/unreadable tree must fail before destructive save cleanup.
            // Failures here are surfaced as RESOURCE_RESTORE_CONFLICT so the UI can
            // tell "deletion refused to protect game resources" apart from an
            // unavailable save directory (audit of 28eb330f, AF2).
            if (restoreExcluded != null) {
                for (sibling in siblings) {
                    try {
                        SavePathSafety.requirePlainDirectoryEntry(sibling)
                        if (!sibling.isDirectory) throw GameSaveException(SaveErrorCode.RESOURCE_RESTORE_CONFLICT)
                        restoreExcluded(sibling, directory)
                    } catch (error: GameSaveException) {
                        if (error.code == SaveErrorCode.RESOURCE_RESTORE_CONFLICT) throw error
                        throw GameSaveException(SaveErrorCode.RESOURCE_RESTORE_CONFLICT, cause = error)
                    } catch (error: IOException) {
                        throw GameSaveException(SaveErrorCode.RESOURCE_RESTORE_CONFLICT, cause = error)
                    }
                }
            }
            val deleted = if (directory.isDirectory) clearSaveDirectory(directory, exclude) else 0
            for (sibling in siblings) {
                SavePathSafety.deleteTreeNoFollow(sibling)
            }
            return deleted
        }

        private fun clearSaveDirectory(directory: File, exclude: (String) -> Boolean): Int {
            val children = directory.listFiles()
                ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            var deleted = 0
            for (child in children) {
                if (exclude.skips(child)) continue
                if (child.isDirectory && !Files.isSymbolicLink(child.toPath())) {
                    deleted += clearSaveDirectory(child, exclude.inside(child))
                    if (child.listFiles()?.isEmpty() == true && !child.delete()) {
                        throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                    }
                } else {
                    if (!child.delete()) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                    deleted++
                }
            }
            return deleted
        }

        internal fun restoreExcludedContents(
            backup: File,
            destination: File,
            exclude: (String) -> Boolean,
            rejectExisting: Boolean = false,
        ) {
            val parent = SavePathSafety.requireSafeRoot(
                destination.parentFile ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE))
            SavePathSafety.requireSafeRoot(backup, parent)
            SavePathSafety.requireSafeRoot(destination, parent)
            SavePathSafety.requirePlainDirectoryEntry(backup)
            SavePathSafety.requirePlainDirectoryEntry(destination)
            val moved = mutableListOf<Pair<File, File>>()
            try {
                fun restoreRecursive(currentBackup: File, currentDest: File, exclude: (String) -> Boolean) {
                    SavePathSafety.requireSafeRoot(currentBackup, backup)
                    SavePathSafety.requireSafeRoot(currentDest, destination)
                    // 不可读的备份目录不是「无可恢复」：必须保留备份并报错（#11）
                    val children = currentBackup.listFiles()
                        ?: throw IOException("Backup directory unreadable: " + currentBackup.path)
                    children.forEach { child ->
                        if (Files.isSymbolicLink(child.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                        if (exclude.skips(child)) {
                            val target = File(currentDest, child.name)
                            if (Files.isSymbolicLink(target.toPath()) || (rejectExisting && target.exists())) {
                                throw GameSaveException(SaveErrorCode.RESOURCE_RESTORE_CONFLICT)
                            }
                            target.parentFile?.let { if (!it.exists() && !it.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR_NAMED, detail = child.name) }
                            if (!child.renameTo(target)) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR_NAMED, detail = child.name)
                            moved += child to target
                        } else if (child.isDirectory) {
                            val subDest = File(currentDest, child.name)
                            restoreRecursive(child, subDest, exclude.inside(child))
                        }
                    }
                }
                restoreRecursive(backup, destination, exclude)
            } catch (t: Throwable) {
                moved.forEach { (backupFile, destinationFile) ->
                    runCatching { if (!destinationFile.renameTo(backupFile)) destinationFile.copyRecursively(backupFile, overwrite = true) }
                }
                if (t is kotlinx.coroutines.CancellationException) throw t
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = t)
            }
        }

        /** Import transaction siblings of a save directory (staging/backup/retained copies). */
        internal fun transactionSiblings(directory: File): List<File> {
            val parent = directory.parentFile ?: return emptyList()
            return listOf(
                directory.name + ".import_staging",
                directory.name + SaveImportTransaction.BACKUP_SUFFIX,
                directory.name + ".import_backup_retained",
                directory.name + ".import_backup_retained1",
                directory.name + ".import_backup_retained2",
            ).map { File(parent, it) }.filter { Files.exists(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) } +
                SaveImportTransaction.recoveryCopies(directory)
        }

        /** Resolve aliases on the app-owned cache root before validating the staged archive. */
        internal fun createZipStaging(cacheDirectory: File): File = try {
            Files.createTempDirectory(cacheDirectory.canonicalFile.toPath(), SystemNnnHost.SAVE_ZIP_STAGING_PREFIX).toFile()
        } catch (failure: IOException) {
            throw GameSaveException(SaveErrorCode.CREATE_TEMP_DIR, cause = failure)
        }

        internal data class ExtractedZip(
            val fileCount: Int,
            val preserveRoot: Boolean,
        )

        /** Parse the actual import stream independently of Android URI acquisition. */
        @Throws(IOException::class)
        internal fun extractZip(input: InputStream, destination: File): Int =
            extractZipWithMetadata(input, destination).fileCount

        @Throws(IOException::class)
        internal fun extractZipWithMetadata(input: InputStream, destination: File): ExtractedZip {
            return ZipInputStream(input).use { zip ->
                val rootPath = destination.canonicalPath
                val entries = mutableSetOf<String>()
                var extracted = 0
                var allMarkedAsSaveRoot = true
                var totalBytes = 0L
                var entry = zip.nextEntry
                val buffer = ByteArray(BUFFER_SIZE)
                while (entry != null) {
                    val name = safeZipEntryName(entry.name)
                    if (!entries.add(name)) throw GameSaveException(SaveErrorCode.DUPLICATE_ZIP_ENTRY, detail = name)
                    if (entries.size > MAX_SAVE_ZIP_FILES) throw GameSaveException(SaveErrorCode.TOO_MANY_ZIP_FILES)
                    val output = File(destination, name).canonicalFile
                    if (!output.path.startsWith(rootPath + File.separator)) {
                        throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = entry.name)
                    }
                    if (entry.isDirectory) {
                        if (!output.exists() && !output.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR_NAMED, detail = name)
                    } else {
                        if (allMarkedAsSaveRoot && !hasTyranorSaveRootExtra(entry.extra)) {
                            allMarkedAsSaveRoot = false
                        }
                        output.parentFile?.let {
                            if (!it.exists() && !it.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR_NAMED, detail = name)
                        }
                        FileOutputStream(output, false).use { out ->
                            var read = zip.read(buffer)
                            while (read != -1) {
                                totalBytes += read.toLong()
                                if (totalBytes > MAX_SAVE_ZIP_BYTES) throw GameSaveException(SaveErrorCode.ZIP_TOO_LARGE)
                                out.write(buffer, 0, read)
                                read = zip.read(buffer)
                            }
                        }
                        if (entry.time > 0L) output.setLastModified(entry.time)
                        extracted++
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
                ExtractedZip(
                    fileCount = extracted,
                    preserveRoot = extracted > 0 && allMarkedAsSaveRoot,
                )
            }
        }

        /** Shared filesystem transaction used by ZIP import; no live save changes before staging passes. */
        @Throws(IOException::class)
        internal fun importSaveDirectory(
            destination: File,
            exclude: (String) -> Boolean,
            restoreExcluded: ((File, File) -> Unit)? = null,
            rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
            transaction: SaveImportTransaction? = null,
            beforeCommit: () -> Unit = {},
            onDirectoryCommitted: () -> Unit = {},
            sourceProvider: () -> File,
        ): Int {
            val staging = File(destination.parentFile, destination.name + ".import_staging")
            val backup = File(destination.parentFile, destination.name + SaveImportTransaction.BACKUP_SUFFIX)
            SavePathSafety.requireSafeRoot(destination)
            SavePathSafety.requirePlainDirectoryEntry(staging)
            SavePathSafety.requirePlainDirectoryEntry(backup)
            beforeCommit()
            // Recover an interrupted exchange before making an empty destination. Otherwise
            // the next import could discard the sole remaining copy of the previous saves.
            if (backup.isDirectory) {
                val destinationEmpty = if (destination.isDirectory) {
                    destination.listFiles()?.isEmpty()
                        ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                } else {
                    false
                }
                when {
                    !destination.exists() || destinationEmpty -> {
                        // A launcher may recreate savedata during the exchange window.
                        // Only remove a confirmed empty directory, never user contents.
                        if (destinationEmpty && !destination.delete()) {
                            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                        }
                        if (!rename(backup, destination)) {
                            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                        }
                    }
                    restoreExcluded != null -> {
                        restoreExcluded(backup, destination)
                        // 引擎资源已搬回后，备份里剩余的旧存档同样停靠而不是删除：
                        // 崩溃恢复场景下它是唯一副本（审查第十轮 #1）
                        parkLeftoverBackup(destination, backup, rename)
                    }
                    else -> parkLeftoverBackup(destination, backup, rename)
                }
            }
            if (!destination.exists() && !destination.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
            if (!destination.isDirectory) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            var committed = false
            var backupConsumed = false
            try {
                val source = sourceProvider()
                SavePathSafety.deleteTreeNoFollow(staging)
                if (!staging.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
                val copied = stageImportContents(source, staging, exclude)
                // Judge the imported content BEFORE the exchange: for restoreExcluded
                // engines the destination later receives non-empty engine resources,
                // which must not flip an all-empty import into a backup deletion
                // (local audit of df6984c, P2-B).
                val stagedAllEmpty = isDirectoryContentEmpty(staging)
                beforeCommit()
                transaction?.prepare(staging, preservePrevious = stagedAllEmpty)
                SavePathSafety.deleteTreeNoFollow(backup)
                if (!rename(destination, backup)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                if (!rename(staging, destination)) {
                    // Failed rollback retains backup for the recovery above on the next import.
                    if (backup.exists()) rename(backup, destination)
                    throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                }
                committed = true
                onDirectoryCommitted()
                // Artemis resources and RPG Maker interop originals stay excluded from
                // imported saves. Retain backup until all those resources are restored.
                restoreExcluded?.invoke(backup, destination)
                // An all-empty import (the user chose a zero-byte ZIP) replaces a possibly
                // non-empty live directory: keep the previous saves in the backup until the
                // next import resolves it, so an accidental clear stays recoverable on disk.
                if (stagedAllEmpty && transaction != null) transaction.preserveUnprovenBackup(backup)
                transaction?.clear()
                backupConsumed = !stagedAllEmpty
                return copied
            } finally {
                SavePathSafety.deleteTreeNoFollow(staging)
                if (committed && backupConsumed) SavePathSafety.deleteTreeNoFollow(backup)
            }
        }

        /**
         * A leftover backup with a non-empty destination means gameplay already wrote new
         * saves after an interrupted exchange: the backup is the only copy of the previous
         * saves and must never be destroyed to free the exchange slot. Park it under a
         * retained name (bounded slots) instead of deleting it.
         */
        private fun parkLeftoverBackup(
            destination: File,
            backup: File,
            rename: (File, File) -> Boolean,
        ) {
            val parent = destination.parentFile ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            val slots = listOf(
                destination.name + ".import_backup_retained",
                destination.name + ".import_backup_retained1",
                destination.name + ".import_backup_retained2",
            )
            for (suffix in slots) {
                val target = File(parent, suffix)
                if (!Files.exists(target.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) && rename(backup, target)) return
            }
            // All retention slots are taken: the oldest retained copy is superseded by
            // two newer unique copies, so reusing its slot keeps the mechanism bounded.
            val oldest = File(parent, slots[0])
            SavePathSafety.deleteTreeNoFollow(oldest)
            if (!rename(backup, oldest)) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
        }

        /** True when [directory] holds at least one regular file and all of them are 0 bytes. */
        private fun isDirectoryContentEmpty(directory: File): Boolean {
            var sawFile = false
            directory.walkTopDown().forEach { file ->
                if (file.isFile) {
                    sawFile = true
                    if (file.length() > 0L) return false
                }
            }
            return sawFile
        }

        /** Filter and count imported saves before the caller can exchange the live directory. */
        internal fun stageImportContents(
            source: File,
            staging: File,
            exclude: (String) -> Boolean,
        ): Int {
            // The import source is a user-provided ZIP, not the mirror target: the
            // mirrorForced 0-byte filter (a legacy-placeholder rule for list/export of
            // the mirror savedata) must not silently drop legitimate empty files here.
            val copied = copyDirectoryContents(source, staging, exclude)
            if (copied == 0) throw GameSaveException(SaveErrorCode.NO_FILES_IN_ZIP)
            return copied
        }

        @Throws(IOException::class)
        private fun copyDirectoryContents(
            source: File,
            destination: File,
            exclude: (String) -> Boolean,
        ): Int {
            var copied = 0
            source.listFiles().orEmpty().forEach { child ->
                if (exclude.skips(child)) return@forEach
                val target = File(destination, child.name)
                if (child.isDirectory) {
                    if (!target.exists() && !target.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR_NAMED, detail = child.name)
                    copied += copyDirectoryContents(child, target, exclude.inside(child))
                } else if (child.isFile) {
                    target.parentFile?.let {
                        if (!it.exists() && !it.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR_NAMED, detail = child.name)
                    }
                    child.copyTo(target, overwrite = true)
                    target.setLastModified(child.lastModified())
                    copied++
                }
            }
            return copied
        }

        internal fun collectFiles(
            directory: File,
            out: MutableList<File>,
            exclude: (String) -> Boolean,
            mirrorForced: Boolean = false,
            strict: Boolean = false,
        ) {
            val children = directory.listFiles()
            if (strict && children == null) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            children.orEmpty().forEach { child ->
                if (exclude.skips(child)) return@forEach
                if (strict && Files.isSymbolicLink(child.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                when {
                    child.isDirectory -> collectFiles(child, out, exclude.inside(child), mirrorForced, strict)
                    child.isFile && includesSaveFile(child, mirrorForced) -> out.add(child)
                }
            }
        }

        @Throws(IOException::class)
        internal fun writeZipContents(
            root: File,
            directory: File,
            zip: ZipOutputStream,
            entries: MutableSet<String>,
            exclude: (String) -> Boolean,
            rename: ((String) -> String)? = null,
            mirrorForced: Boolean = false,
            strict: Boolean = false,
            encodePayload: ((ByteArray) -> ByteArray)? = null,
            shouldEncode: ((String) -> Boolean)? = null,
            markTyranorSaveRoot: Boolean = false,
        ): Int {
            var written = 0
            val children = directory.listFiles()
            if (strict && children == null) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            children.orEmpty().forEach { child ->
                if (exclude.skips(child)) return@forEach
                if (strict && Files.isSymbolicLink(child.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                if (child.isDirectory) {
                    if (strict) SavePathSafety.requireSafeRoot(child, root)
                    written += writeZipContents(
                        root, child, zip, entries, exclude.inside(child), rename, mirrorForced, strict,
                        encodePayload, shouldEncode, markTyranorSaveRoot,
                    )
                } else if (child.isFile && includesSaveFile(child, mirrorForced)) {
                    if (strict) SavePathSafety.requireSafeFile(root, child)
                    val relative = root.toPath().relativize(child.toPath()).toString()
                        .replace(File.separatorChar, '/')
                    val renamedName = rename?.let { fn ->
                        val parts = relative.split('/')
                        safeZipEntryName(parts.dropLast(1).plus(fn(parts.last())).joinToString("/"))
                    }
                    // 换名后若与已有条目重名，回退原名，避免整条备份被静默丢弃
                    val safeName = if (renamedName != null && renamedName !in entries) renamedName else safeZipEntryName(relative)
                    if (!entries.add(safeName)) return@forEach
                    zip.putNextEntry(
                        ZipEntry(safeName).apply {
                            time = child.lastModified()
                            if (markTyranorSaveRoot) extra = appendTyranorSaveRootExtra(extra)
                        },
                    )
                    // 载荷转码只改内容、不改条目名；无转码时保持原来的流式复制（大文件不整读进内存）。
                    // 只有**最终条目名是标准存档名**时才转码：重命名映射做不到的键会保留原名
                    // （例如插件自定义的 `plugin.bin`），它们的明文 JSON 一旦被压成 deflate，
                    // 导入侧按字节复制回来、转换层也不会还原，那个文件就永久坏了。
                    val encodeThis = encodePayload != null && (shouldEncode?.invoke(safeName) ?: true)
                    if (encodeThis) {
                        zip.write(encodePayload!!.invoke(child.readBytes()))
                    } else {
                        FileInputStream(child).use { input -> input.copyTo(zip) }
                    }
                    zip.closeEntry()
                    written++
                }
            }
            return written
        }

        // Only mirror-forced KRKR saves can contain legacy empty placeholders. Other
        // engines may use legitimate empty files; list and export share this rule.
        private fun includesSaveFile(file: File, mirrorForced: Boolean): Boolean =
            !mirrorForced || file.length() > 0L

        @Throws(IOException::class)
        private fun safeZipEntryName(raw: String?): String {
            val name = raw?.replace('\\', '/')?.trim('/').orEmpty()
            if (name.isBlank() || name.startsWith("/") || name.contains("../")) {
                throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = raw.orEmpty())
            }
            return name
        }

        private const val BUFFER_SIZE = 16 * 1024
        private const val MAX_SAVE_ZIP_FILES = 20_000
        private const val MAX_SAVE_ZIP_BYTES = 1024L * 1024L * 1024L

        // 导入互斥锁：UI 层的 taskRunning 守卫会随 Activity 重建丢失（旋转屏幕时
        // 旧协程的阻塞 IO 仍在后台跑完），进程级锁保证不会对同一存档并发导入
        private val importLock = Any()

        /**
         * 剥掉导入包的「外层文件夹」包装：外部存档备份常整包为一层或多层目录
         * （如 `save/`、`Save/`、`saves/`、`savedata/`，或 `www/save/`），直接复制到存档目录
         * 会多套一层（如 `savedata/save/`、`saves/saves/`）导致引擎读不到。只要当前目录
         * 「仅含一个子目录」就继续下钻（上限 [MAX_UNWRAP_DEPTH] 层）；含散文件或多个条目时
         * 视为已是内容根、原样返回。下钻后若无可复制内容，由调用方以 `copied == 0` 拦截，
         * 不会清空旧存档。
         *
         * 语义目录绝不剥离（仅 RPG Maker MV/MZ）：若唯一子目录是 `original/`（转化留底）
         * 或 `deleted/`（删除归置），停止下钻——否则会进入该目录内部，绕过 excludeFor 对
         * 目录名的过滤，把历史留底/已归置文件当成活动存档复制，用旧备份覆盖当前存档。
         *
         * 对 RPG Maker MV/MZ、EasyRPG 生效无条件单目录剥壳；AGE 和 ShiinaRio 只识别各自约定的一层包装，MAGES. 和 Minori 只识别
         * 从 `savedata/` 起的各级目录，[launchTarget] 为 MAGES. 的 profile；
         * 对 QLIE 仅在非自有导出且最多 [MAX_UNWRAP_DEPTH] 层单目录链中命中不区分大小写的 `SaveData` 包装目录时
         * 剥除到首个 `SaveData` 目录为止，不含 `SaveData` 包装的单子目录（如应用自身导出的 `profile/slot.dat`）保留原相对路径。
         * 其它引擎的顶层目录（如 `system/`、插件数据目录）可能带语义，剥离会改变文件结构；
         * 其余引擎原样返回 [extracted]。
         */
        internal fun unwrapOuterDirs(
            extracted: File,
            engine: EngineType,
            launchTarget: String = "",
            preserveRoot: Boolean = false,
        ): File {
            if (engine == EngineType.QLIE) {
                return if (preserveRoot) extracted else unwrapNamedOuterDir(extracted, "SaveData")
            }
            if (engine == EngineType.MAJIRO) {
                fun onlyDirectory(parent: File): File? = parent.listFiles()?.singleOrNull()
                    ?.takeIf { !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.isDirectory }
                val outer = onlyDirectory(extracted) ?: return extracted
                if (outer.name.equals("savedata", ignoreCase = true)) return outer
                return onlyDirectory(outer)?.takeIf { it.name.equals("savedata", ignoreCase = true) } ?: extracted
            }
            if (engine == EngineType.SHIINARIO) {
                // 手工压缩 scn 时可能多一层包装。无方案目录的平铺档不能确定恢复目标。
                val root = extracted.listFiles()?.singleOrNull()
                    ?.takeIf { it.isDirectory && it.name == "scn" }
                    ?: extracted
                val schemes = root.listFiles() ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                if (schemes.any { child -> child.isDirectory && HostSaveFilter.isShiinaRioReserved(child.name) }) {
                    throw GameSaveException(SaveErrorCode.FOREIGN_SAVE_ARCHIVE)
                }
                if (schemes.isEmpty() || schemes.any { !it.isDirectory || it.name == "scn" ||
                        it.name == ".tyranor" || it.name == "openshiina" }) {
                    throw GameSaveException(SaveErrorCode.NO_FILES_IN_ZIP)
                }
                return root
            }
            if (engine == EngineType.IMPACTO || engine == EngineType.MINORI) {
                return unwrapSavedataHost(extracted, engine, launchTarget)
            }
            if (engine == EngineType.AGE) {
                val root = extracted.listFiles()?.singleOrNull()
                    ?.takeIf { it.isDirectory && it.name.equals("ome-data", ignoreCase = true) } ?: extracted
                // 宿主原生 ZIP 将存档平铺，需由宿主校验游戏身份、清单与校验和再还原。
                if (File(root, "ome-game.txt").isFile && File(root, "manifest.txt").isFile) {
                    throw GameSaveException(SaveErrorCode.AGE_HOST_ARCHIVE)
                }
                return root
            }
            val isRpgWeb = RpgSaveFormat.isRpgWebEngine(engine)
            if (!isRpgWeb && engine != EngineType.EASYRPG) return extracted
            var current = extracted
            var depth = 0
            while (depth < MAX_UNWRAP_DEPTH) {
                val only = current.listFiles().orEmpty().singleOrNull() ?: return current
                if (!only.isDirectory) return current
                if (isRpgWeb && isSemanticSaveDirName(only.name)) return current
                current = only
                depth++
            }
            return current
        }

        /**
         * 只接受能确认属于本引擎的包。带 `savedata/` 起的包装时，后面各级必须逐级对应；内容根以下逐项核对，
         * 每一项都须是 [HostSaveFilter] 认得的存档或宿主自用文件，并且至少有一个存档。
         */
        private fun unwrapSavedataHost(extracted: File, engine: EngineType, profile: String): File {
            fun foreign(): Nothing = throw GameSaveException(SaveErrorCode.FOREIGN_SAVE_ARCHIVE)
            if (extracted.walkTopDown().none { it.isFile }) throw GameSaveException(SaveErrorCode.NO_FILES_IN_ZIP)
            val wrappers = if (engine == EngineType.MINORI) listOf("savedata", "Minori")
            else listOf("savedata", "MAGES", profile)
            var root = extracted
            var unwrapping = false
            for (name in wrappers) {
                val next = root.listFiles()?.singleOrNull()
                    ?.takeIf { !Files.isSymbolicLink(it.toPath()) && it.isDirectory && it.name.equals(name, ignoreCase = true) }
                if (next != null) {
                    root = next
                    unwrapping = true
                } else if (unwrapping) foreign()
            }
            var saves = 0
            fun check(directory: File, filter: HostSaveFilter) {
                val children = directory.listFiles() ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                for (child in children) {
                    if (filter.isHostEntry(child.name)) continue
                    if (Files.isSymbolicLink(child.toPath()) || filter.skips(child)) foreign()
                    if (child.isDirectory) check(child, filter.inside(child.name)) else saves++
                }
            }
            check(root, checkNotNull(HostSaveFilter.of(engine, profile)))
            if (saves == 0) foreign()
            return root
        }

        private fun unwrapNamedOuterDir(extracted: File, wrapperName: String): File {
            var current = extracted
            var depth = 0
            while (depth < MAX_UNWRAP_DEPTH) {
                val only = current.listFiles().orEmpty().singleOrNull() ?: return extracted
                if (java.nio.file.Files.isSymbolicLink(only.toPath()) || !only.isDirectory) return extracted
                current = only
                depth++
                if (only.name.equals(wrapperName, ignoreCase = true)) return current
            }
            return extracted
        }

        /** 存档目录内的语义子目录名（互通留底/删除归置），导入剥壳时不得穿越。 */
        private fun isSemanticSaveDirName(name: String): Boolean =
            name.equals(RpgSaveFormat.ORIGINAL_DIR, ignoreCase = true) ||
                name.equals(RpgSaveSync.DELETED_DIR, ignoreCase = true)

        private const val MAX_UNWRAP_DEPTH = 3

        // 私有 ZIP Extra Field（Header ID 0x5954，载荷 "TYNROOT1"）：标记本应用从存档根直接导出的
        // 条目，不改变条目路径与 SaveContentHash，用于往返导入时避免误剥存档内同名 SaveData 子目录。
        private const val TYRANOR_SAVE_ROOT_EXTRA_ID = 0x5954
        private val TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD = "TYNROOT1".toByteArray(Charsets.US_ASCII)
        private val TYRANOR_SAVE_ROOT_EXTRA = ByteArray(4 + TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD.size).apply {
            this[0] = (TYRANOR_SAVE_ROOT_EXTRA_ID and 0xFF).toByte()
            this[1] = ((TYRANOR_SAVE_ROOT_EXTRA_ID ushr 8) and 0xFF).toByte()
            this[2] = (TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD.size and 0xFF).toByte()
            this[3] = ((TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD.size ushr 8) and 0xFF).toByte()
            System.arraycopy(TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD, 0, this, 4, TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD.size)
        }

        internal fun appendTyranorSaveRootExtra(existing: ByteArray?): ByteArray {
            if (existing == null || existing.isEmpty()) return TYRANOR_SAVE_ROOT_EXTRA.copyOf()
            if (existing.size + TYRANOR_SAVE_ROOT_EXTRA.size > 0xFFFF) return existing.copyOf()
            return existing + TYRANOR_SAVE_ROOT_EXTRA
        }

        internal fun hasTyranorSaveRootExtra(extra: ByteArray?): Boolean {
            if (extra == null || extra.size < 4 + TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD.size) return false
            var offset = 0
            while (offset + 4 <= extra.size) {
                val id = (extra[offset].toInt() and 0xFF) or ((extra[offset + 1].toInt() and 0xFF) shl 8)
                val size = (extra[offset + 2].toInt() and 0xFF) or ((extra[offset + 3].toInt() and 0xFF) shl 8)
                val dataStart = offset + 4
                val nextOffset = dataStart + size
                if (nextOffset > extra.size) return false
                if (id == TYRANOR_SAVE_ROOT_EXTRA_ID && size == TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD.size) {
                    var matched = true
                    for (i in TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD.indices) {
                        if (extra[dataStart + i] != TYRANOR_SAVE_ROOT_EXTRA_PAYLOAD[i]) {
                            matched = false
                            break
                        }
                    }
                    if (matched) return true
                }
                offset = nextOffset
            }
            return false
        }
    }
}
