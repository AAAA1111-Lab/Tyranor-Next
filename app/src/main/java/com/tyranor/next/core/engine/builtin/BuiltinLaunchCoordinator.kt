package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.content.Intent
import android.util.Log
import com.core.diagnostics.DiagnosticSeverity
import com.core.engine.LaunchContract
import com.core.engine.PlayerOrientationTrampolineActivity
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.CmvsDiagnosticFailure
import com.tyranor.next.core.game.launch.EthornellOperationGate
import com.tyranor.next.core.game.launch.LaunchDiagnostics
import com.tyranor.next.core.game.launch.LaunchFailureBus
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.launch.readCmvsDiagnosticFailure
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.playtime.GamePlaytimeRepository
import com.tyranor.next.core.game.storage.GameDataKeys
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private const val TAG = "EngineLauncher"

/** 一次内置启动尝试的计时会话数据；仅在支持计时且游戏 URI 非空时生成。 */
internal data class BuiltinPlaytimeSession(
    val sessionId: String,
    val sessionOrder: Long,
    val wallStartedAt: Long,
    /** 时长记入哪份档案的键；多数游戏就是它的路径。 */
    val dataKey: String,
)

/** 仅支持计时且游戏 URI 非空时依次生成墙钟时间、排序键与会话 ID；否则不调用任何注入函数。 */
internal fun builtinPlaytimeSession(
    engine: EngineType,
    gameUri: String,
    now: () -> Long,
    nextOrder: (Long) -> Long,
    newSessionId: () -> String,
    dataKey: String = gameUri,
): BuiltinPlaytimeSession? {
    if (!GamePlaytimeRepository.supports(engine) || gameUri.isBlank()) return null
    val wallStartedAt = now()
    val sessionOrder = nextOrder(wallStartedAt)
    val sessionId = newSessionId()
    return BuiltinPlaytimeSession(sessionId = sessionId, sessionOrder = sessionOrder, wallStartedAt = wallStartedAt, dataKey = dataKey)
}

/**
 * 纯 Kotlin 的内置分发尝试序列：
 * 取消检查 → 运行库包准备 → 构建并附加 Intent → 第二次取消检查 → 启动前准备 → 记录分发时刻 → 启动 → 启动后回查 → 完成。
 *
 * 运行库包准备在异常分类之外：必要包失败直接返回，可选包降级后继续；
 * 构建结果可携带类型化失败，直接返回且不进入附加/启动阶段；
 * 其余阶段抛出的 [CancellationException] 原样传播，其他异常交给 [classifyFailure]。
 */
internal suspend fun <I> runBuiltinLaunchAttempt(
    runtimePacks: List<BuiltinRuntimePack>,
    ensurePack: (String) -> Boolean,
    onOptionalPackUnavailable: (String) -> Unit,
    build: suspend () -> I,
    attach: (I) -> Unit,
    checkActive: suspend () -> Unit = { currentCoroutineContext().ensureActive() },
    prepareStart: (I) -> Unit,
    start: (I) -> Unit,
    afterStart: suspend (I, Long) -> LaunchResult.Failure? = { _, _ -> null },
    publishFailure: (LaunchResult.Failure) -> Unit = {},
    complete: () -> LaunchResult,
    classifyFailure: (Exception) -> LaunchResult,
    now: () -> Long = System::currentTimeMillis,
    buildFailure: (I) -> LaunchResult.Failure? = { null },
    onRequiredPackUnavailable: (String) -> Unit = {},
    onPostDispatchError: (Exception) -> Unit = {},
): LaunchResult {
    checkActive()
    val packResult = ensureBuiltinRuntimePacks(
        dependencies = runtimePacks,
        ensure = ensurePack,
        onOptionalUnavailable = onOptionalPackUnavailable,
    )
    if (packResult is BuiltinRuntimePackResult.MissingRequired) {
        onRequiredPackUnavailable(packResult.packId)
        return LaunchResult.Failure.EngineLibraryPackFailed(packResult.packId)
    }
    return try {
        val built = build()
        buildFailure(built)?.let { return it }
        attach(built)
        checkActive()
        prepareStart(built)
        val dispatchedAt = now()
        start(built)
        val failure = try {
            afterStart(built, dispatchedAt)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onPostDispatchError(error)
            null
        }
        if (failure != null) {
            publishFailure(failure)
            return failure
        }
        return try {
            complete()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onPostDispatchError(error)
            LaunchResult.Success
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        classifyFailure(error)
    }
}

/**
 * 在内置 Intent 上追加共享 extras，保持同名键覆盖顺序：
 * ROOT_URI 与设置键 → 诊断身份 → CMVS 令牌 → 本次计时会话；路径别名与显式布尔等既有 extras 原样保留。
 */
internal fun attachBuiltinSharedExtras(
    intent: Intent,
    game: ScanGame,
    diagnostics: LaunchDiagnostics?,
    cmvsToken: String?,
    playtime: BuiltinPlaytimeSession?,
    settingsKey: String = game.uri,
) {
    intent.putExtra(LaunchContract.ROOT_URI, game.uri)
    intent.putExtra(LaunchContract.SETTINGS_DATA_KEY, settingsKey)
    diagnostics?.attach(intent)
    cmvsToken?.let { intent.putExtra(LaunchContract.CMVS_LAUNCH_TOKEN, it) }
    if (playtime != null) {
        intent.putExtra(LaunchContract.PLAYTIME_SESSION_ID, playtime.sessionId)
        intent.putExtra(LaunchContract.PLAYTIME_SESSION_STARTED_AT, playtime.sessionOrder)
        intent.putExtra(LaunchContract.PLAYTIME_SESSION_WALL_STARTED_AT, playtime.wallStartedAt)
        intent.putExtra(LaunchContract.PLAYTIME_DATA_KEY, playtime.dataKey)
    }
}

/**
 * 内置路径的 Android 粘合：真实准备运行库包、追加共享 extras、发放 Ethornell 令牌、启动 Activity，
 * 并在 CMVS 分发后回查宿主失败。仅处理内置公共分发，不承担宿主专属准备。
 */
internal suspend fun dispatchBuiltinLaunch(
    context: Context,
    game: ScanGame,
    settings: ResolvedEngineSettings,
    diagnostics: LaunchDiagnostics?,
    cmvsToken: String?,
    onDispatched: () -> Unit,
    buildIntent: suspend () -> BuiltinDispatchIntent,
    classifyFailure: (Exception) -> LaunchResult,
    complete: (() -> Unit) -> LaunchResult,
    ensurePack: (Context, String) -> Boolean = { ctx, packId ->
        NativeRuntimePack.ensure(ctx.applicationContext, packId)
    },
    startActivity: (Context, Intent) -> Unit = { ctx, intent -> ctx.startActivity(intent) },
    issueEthornellToken: (Context, String) -> String = { ctx, identity ->
        EthornellOperationGate.issue(ctx, identity)
    },
    now: () -> Long = System::currentTimeMillis,
    nextSessionOrder: (Context, Long) -> Long = { ctx, wallStartedAt ->
        GamePlaytimeRepository.nextSessionOrder(ctx, wallStartedAt)
    },
    newSessionId: () -> String = { UUID.randomUUID().toString() },
    delayForCmvs: suspend (Long) -> Unit = { delay(it) },
    readCmvsFailure: (File, String, Long) -> CmvsDiagnosticFailure? = ::readCmvsDiagnosticFailure,
    awaitCmvsForwardOutcome: (suspend () -> PlayerOrientationTrampolineActivity.ForwardOutcome?)? = null,
    publishFailure: (LaunchResult.Failure) -> Unit = { failure -> LaunchFailureBus.publish(failure) },
): LaunchResult = runBuiltinLaunchAttempt(
    runtimePacks = BuiltinEngineRegistry.runtimePacks(game.engine, settings),
    ensurePack = { packId -> ensurePack(context, packId) },
    onOptionalPackUnavailable = { packId ->
        val message = if (packId == NativeRuntimePack.PACK_IJK) {
            "IJK runtime pack unavailable, launching without video overlay"
        } else {
            "optional runtime pack unavailable pack=$packId"
        }
        Log.w(TAG, message)
        diagnostics?.record("VIDEO_RUNTIME_UNAVAILABLE", "PREPARE", DiagnosticSeverity.WARN)
    },
    build = buildIntent,
    buildFailure = { it.failure },
    attach = { dispatched ->
        val intent = requireNotNull(dispatched.intent) { "dispatch intent missing" }
        val keys = GameDataKeys.of(context, game.uri)
        attachBuiltinSharedExtras(
            intent = intent,
            game = game,
            diagnostics = diagnostics,
            cmvsToken = cmvsToken,
            playtime = builtinPlaytimeSession(
                engine = game.engine,
                gameUri = game.uri,
                now = now,
                nextOrder = { wallStartedAt -> nextSessionOrder(context, wallStartedAt) },
                newSessionId = newSessionId,
                dataKey = keys.playtime,
            ),
            settingsKey = keys.settings,
        )
    },
    prepareStart = { dispatched ->
        val intent = requireNotNull(dispatched.intent) { "dispatch intent missing" }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (game.engine == EngineType.ETHORNELL) {
            intent.putExtra(
                LaunchContract.ETHORNELL_DISPATCH_TOKEN,
                issueEthornellToken(context, game.uri),
            )
        }
    },
    start = { dispatched ->
        val intent = requireNotNull(dispatched.intent) { "dispatch intent missing" }
        dispatched.beforeStart?.invoke(context, intent)
        startActivity(context, intent)
    },
    afterStart = { _, dispatchedAt ->
        if (cmvsToken == null) {
            null
        } else {
            val callerContext = currentCoroutineContext()
            when (awaitCmvsForwardOutcome?.invoke()) {
                PlayerOrientationTrampolineActivity.ForwardOutcome.FAILED ->
                    LaunchResult.Failure.StartFailed(null)
                PlayerOrientationTrampolineActivity.ForwardOutcome.CANCELLED -> null
                PlayerOrientationTrampolineActivity.ForwardOutcome.FORWARDED,
                null -> {
                    withContext(NonCancellable) {
                        delayForCmvs(1800)
                        val error = readCmvsFailure(context.filesDir, cmvsToken, dispatchedAt)
                        if (error == null) {
                            null
                        } else {
                            diagnostics?.cmvsErrorReportedByHost = error.reported
                            diagnostics?.cmvsErrorUnassociated = !error.associated
                            val failure = LaunchResult.Failure.CmvsInitFailed(error.code)
                            if (!callerContext.isActive) {
                                publishFailure(failure)
                            }
                            failure
                        }
                    }
                }
            }
        }
    },
    publishFailure = publishFailure,
    complete = { complete(onDispatched) },
    classifyFailure = classifyFailure,
    now = now,
    onRequiredPackUnavailable = { packId ->
        Log.w(TAG, "engine runtime pack unavailable pack=$packId")
    },
    onPostDispatchError = { error ->
        Log.w(TAG, "built-in post-dispatch bookkeeping failed type=${error.javaClass.simpleName}")
    },
)
