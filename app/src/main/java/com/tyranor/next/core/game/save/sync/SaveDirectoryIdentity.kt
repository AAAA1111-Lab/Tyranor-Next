package com.tyranor.next.core.game.save.sync

import android.os.Build
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.ShiinaRioHostContract
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.EthornellSaveCapability
import com.tyranor.next.core.game.save.GameSaveManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

internal const val SAVE_DIRECTORY_KEY_PREFIX = "save-directory:"

/** Replacing a parent save tree also changes every nested game's save directory. */
internal fun saveDirectoryScopesOverlap(first: String, second: String): Boolean {
    if (first == second) return true
    if (!first.startsWith(SAVE_DIRECTORY_KEY_PREFIX) || !second.startsWith(SAVE_DIRECTORY_KEY_PREFIX)) return false
    val firstPath = first.removePrefix(SAVE_DIRECTORY_KEY_PREFIX)
    val secondPath = second.removePrefix(SAVE_DIRECTORY_KEY_PREFIX)
    if (firstPath.isBlank() || secondPath.isBlank()) return true
    return try {
        val a = File(firstPath).toPath().toAbsolutePath().normalize()
        val b = File(secondPath).toPath().toAbsolutePath().normalize()
        a.startsWith(b) || b.startsWith(a)
    } catch (_: java.nio.file.InvalidPathException) {
        true // A malformed managed scope cannot establish independence.
    }
}

/** External players cannot report host-process lifetime to Tyranor and require explicit exit confirmation. */
internal fun requiresExternalSaveExitConfirmation(
    engine: EngineType,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = engine == EngineType.YURIS ||
    engine == EngineType.EASYRPG ||
    engine == EngineType.QLIE ||
    engine == EngineType.AGE ||
    engine == EngineType.MAJIRO ||
    engine == EngineType.SHIINARIO ||
    engine == EngineType.IMPACTO ||
    engine == EngineType.MINORI ||
    (engine == EngineType.RENPY && sdkInt >= Build.VERSION_CODES.R)

/** 首次启动可写入旧存档，关闭 WebDAV 也要按实际目录保护外置交接。 */
internal fun migratesSavesOnExternalLaunch(engine: EngineType): Boolean =
    engine == EngineType.AGE || engine == EngineType.SHIINARIO || engine == EngineType.MAJIRO ||
        engine == EngineType.IMPACTO || engine == EngineType.MINORI

/**
 * 导入中断时原目录可能只剩备份。这些宿主下次启动会新建存档目录，ShiinaRio 还会切换位置，
 * 因此交接前先把备份移回。
 */
internal fun restoresInterruptedImportOnLaunch(engine: EngineType): Boolean =
    engine == EngineType.SHIINARIO || engine == EngineType.IMPACTO ||
        engine == EngineType.MINORI || engine == EngineType.QLIE

/** 启动前须确认物理目录、恢复交换并持久化运行标记。其他宿主保留既有交接策略。 */
internal fun requiresPhysicalSaveHandoff(engine: EngineType): Boolean = engine == EngineType.MAJIRO

internal fun missingRequiredSaveKey(engine: EngineType, key: String?): Boolean =
    requiresPhysicalSaveHandoff(engine) && key == null

/** 外置宿主直接读写游戏目录的引擎：启动与存档解析须使用物理目录校验，禁止信任第三方 DocumentProvider 路径映射。 */
internal fun requiresPhysicalHostDirectory(engine: EngineType): Boolean =
    requiresPhysicalSaveHandoff(engine) || engine == EngineType.N2SYSTEM ||
        engine == EngineType.AI5WIN || engine == EngineType.QLIE

internal fun storagePermissionCandidate(engine: EngineType, path: String?, mapUri: () -> String?): String? =
    path ?: if (requiresPhysicalHostDirectory(engine)) mapUri() else null

internal fun requiresDurableLaunch(engine: EngineType, runtimeModulePackageName: String?): Boolean =
    runtimeModulePackageName != null || requiresPhysicalSaveHandoff(engine)

/**
 * Engines whose launches must resolve their save-directory admission key even while WebDAV is
 * disabled: XSYS4 enforces legacy save import & directory locks, and external players with durable
 * exit markers must scope each launch to its own save directory rather than recording a wildcard
 * null activeKey that blocks unrelated games.
 */
internal fun requiresSaveDirectoryLaunchAdmission(
    engine: EngineType,
    webDavEnabled: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = engine == EngineType.XSYS4 ||
    requiresExternalSaveExitConfirmation(engine, sdkInt) ||
    webDavEnabled

/**
 * External launches whose durable exit marker MUST succeed on disk before dispatching the Intent.
 * Third-party runtime modules with declared saves and QLIE redirected launches have no fallback
 * session evidence when WebDAV is off, so a failed prepare write must abort launch before dispatch.
 */
internal fun requiresStrictExternalLaunchPrepare(
    engine: EngineType,
    runtimeModulePackageName: String?,
): Boolean = runtimeModulePackageName != null || engine == EngineType.QLIE

/** Launch admission and whole-library sync only manage engines with a usable save interface. */
internal fun supportsManagedSave(engine: EngineType, sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
    GameSaveManager.supportsFileSaves(engine, sdkInt) &&
        (engine != EngineType.ETHORNELL || EthornellSaveCapability.available)

internal sealed interface SaveSyncLaunchAdmission {
    data object Disabled : SaveSyncLaunchAdmission
    data object Unmanaged : SaveSyncLaunchAdmission
    data object Unresolved : SaveSyncLaunchAdmission
    data class Directory(
        val key: String,
        val exclusiveMutation: Boolean = false,
        /** Changes re-admission even when a module reuses the same physical folder. */
        val bindingIdentity: String? = null,
    ) : SaveSyncLaunchAdmission
}

/** Re-admit after waiting; every managed launch shares the save-replacement fence. */
internal suspend fun <T> withSaveSyncLaunchAdmission(
    resolve: () -> SaveSyncLaunchAdmission,
    managed: suspend (SaveSyncLaunchAdmission.Directory?) -> T,
    unmanaged: suspend () -> T,
): T {
    class Completed(val value: T)
    while (true) {
        currentCoroutineContext().ensureActive()
        val admission = resolve()
        if (admission == SaveSyncLaunchAdmission.Unmanaged) return unmanaged()
        suspend fun admitted(): Completed? {
            if (resolve() != admission) return null
            return Completed(managed(admission as? SaveSyncLaunchAdmission.Directory))
        }
        val completed = if (admission is SaveSyncLaunchAdmission.Directory) {
            SaveSyncLocks.active(admission.key) {
                if (admission.exclusiveMutation) SaveSyncLocks.mutation { admitted() }
                else SaveSyncLocks.mutation(admission.key) { admitted() }
            }
        } else SaveSyncLocks.mutation { admitted() }
        if (completed != null) return completed.value
    }
}

/**
 * ShiinaRio 宿主会在游戏运行期间把存档迁到新位置。新旧位置共用旧路径作标识，
 * 这样迁移前写下的运行标记、同步基线和未完成的恢复在迁移后仍能对应。
 */
internal fun saveDirectoryKey(engine: EngineType, directory: File): String {
    val path = directory.canonicalPath
    val host = File(path).takeIf { engine == EngineType.SHIINARIO && it.name.equals("scn", ignoreCase = true) }?.parentFile
    val savedata = host?.takeIf { it.name.equals(ShiinaRioHostContract.SAVE_HOST_DIRECTORY, ignoreCase = true) }?.parentFile
    val gameRoot = savedata?.takeIf { it.name.equals("savedata", ignoreCase = true) }?.parentFile
    return SAVE_DIRECTORY_KEY_PREFIX +
        (gameRoot?.let { File(it, ShiinaRioHostContract.LEGACY_SAVE_DIRECTORY).path } ?: path)
}

/** History stays URI-scoped; writers and launch admission share the actual save directory. */
internal fun saveDirectoryIdentity(game: ScanGame, directory: (ScanGame) -> File?): String =
    directory(game)?.let { saveDirectoryKey(game.engine, it) } ?: game.uri

/** Optional launch bookkeeping must neither resolve saves while disabled nor prevent an engine start. */
internal fun optionalSaveSyncLaunchAdmission(
    enabled: () -> Boolean,
    resolve: () -> String?,
): SaveSyncLaunchAdmission {
    val optedIn = try {
        enabled()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return SaveSyncLaunchAdmission.Disabled
    }
    if (!optedIn) return SaveSyncLaunchAdmission.Disabled
    val key = try {
        resolve()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    return key?.let { SaveSyncLaunchAdmission.Directory(it) } ?: SaveSyncLaunchAdmission.Unresolved
}

internal fun relatedSaveUris(
    game: ScanGame,
    library: List<ScanGame>,
    directory: (ScanGame) -> File?,
): Set<String> {
    val target = saveDirectoryIdentity(game, directory)
    return library.filter { other ->
        other.uri == game.uri || saveDirectoryScopesOverlap(saveDirectoryIdentity(other, directory), target)
    }.mapTo(mutableSetOf(game.uri)) { it.uri }
}
