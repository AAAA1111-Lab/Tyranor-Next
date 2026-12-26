package com.tyranor.next.core.game.save.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import com.tyranor.next.core.engine.external.QlieHostContract
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 接收受支持外置宿主（当前为 QLIE 宿主）在引擎会话彻底停止后发出的退出回执。
 *
 * 安全性依赖主 App 每次受管理启动生成并仅经显式 Intent 下发给目标宿主的 128 位随机
 * `EXIT_TOKEN` 与 `GAME_ID` 精确配对：未知、重放、非法载荷或仍在交棒中的令牌一律静默忽略。
 */
class ExternalLaunchExitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = try {
            intent?.action
        } catch (_: RuntimeException) {
            return
        }
        if (action != ACTION_EXTERNAL_LAUNCH_EXITED) return
        val engine: String
        val uri: String
        val token: String
        try {
            engine = intent?.getStringExtra(QlieHostContract.EXTRA_ENGINE).orEmpty()
            uri = intent?.getStringExtra(QlieHostContract.EXTRA_GAME_ID).orEmpty()
            token = intent?.getStringExtra(QlieHostContract.EXTRA_EXIT_TOKEN).orEmpty()
        } catch (_: RuntimeException) {
            // Malformed or hostile Parcelable extras must never crash the exported receiver.
            return
        }
        if (engine != QlieHostContract.ENGINE_ID) return
        if (!QlieHostContract.isValidGameId(uri)) return
        if (!QlieHostContract.isValidExitToken(token)) return
        val appContext = context.applicationContext
        val pendingResult = goAsync() ?: return
        dispatchExitAck(
            scope = scope,
            broadcastTimeoutMs = ACK_TIMEOUT_MS,
            acknowledge = { SaveSyncRuntime.acknowledgeExternalExit(appContext, uri, token) },
            onError = { failure ->
                AppDiagnostics.record(
                    AppDiagnosticOperation.GAME_SAVE,
                    "EXTERNAL_EXIT_ACK",
                    error = failure,
                    warning = true,
                )
            },
            onBroadcastFinished = { pendingResult.finish() },
        )
    }

    companion object {
        private const val ACK_TIMEOUT_MS = 4_000L
        const val ACTION_EXTERNAL_LAUNCH_EXITED = "com.tyranor.next.action.EXTERNAL_LAUNCH_EXITED"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * 将广播等待预算与回执处理生命周期解耦：广播超时只结束 `PendingResult`，
         * 不取消仍在等待全局 `mutation` 锁的有效回执；待锁释放后由 [acknowledge]
         * 内部复核 URI 与精确令牌，已退休令牌保持无操作。
         */
        internal fun dispatchExitAck(
            scope: CoroutineScope,
            broadcastTimeoutMs: Long,
            acknowledge: suspend () -> Boolean,
            onError: (Exception) -> Unit,
            onBroadcastFinished: () -> Unit,
        ): Job {
            val ackJob = scope.launch {
                try {
                    acknowledge()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    onError(failure)
                }
            }
            scope.launch(Dispatchers.Default) {
                try {
                    withTimeoutOrNull(broadcastTimeoutMs) { ackJob.join() }
                } finally {
                    onBroadcastFinished()
                }
            }
            return ackJob
        }
    }
}
