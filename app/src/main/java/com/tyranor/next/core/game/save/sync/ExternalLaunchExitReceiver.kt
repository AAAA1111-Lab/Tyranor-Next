package com.tyranor.next.core.game.save.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.tyranor.next.core.engine.external.QlieHostContract
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
        if (uri.isBlank() || uri.length > QlieHostContract.MAX_GAME_ID_LENGTH) return
        if (!QlieHostContract.isValidExitToken(token)) return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        scope.launch {
            try {
                withTimeoutOrNull(ACK_TIMEOUT_MS) {
                    SaveSyncRuntime.acknowledgeExternalExit(appContext, uri, token)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "Ignoring failed external launch exit ack", failure)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "ExternalLaunchExit"
        private const val ACK_TIMEOUT_MS = 4_000L
        const val ACTION_EXTERNAL_LAUNCH_EXITED = "com.tyranor.next.action.EXTERNAL_LAUNCH_EXITED"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
