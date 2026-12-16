package com.tyranor.next.core.game.launch

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * 宿主进程失败（例如 CMVS 在 separate process 里启动失败）发生在启动调用返回之后。
 * UI 侧的启动协程可能已被导航取消，因此把失败发布到进程级总线，由常驻界面消费一次。
 */
object LaunchFailureBus {
    private val current = MutableStateFlow<LaunchResult.Failure?>(null)
    private val observerLock = Any()
    private var observerCount = 0

    val failure: StateFlow<LaunchResult.Failure?> = current.asStateFlow()

    @JvmStatic
    fun attachObserver() {
        synchronized(observerLock) {
            observerCount += 1
        }
    }

    @JvmStatic
    fun detachObserver() {
        synchronized(observerLock) {
            observerCount = (observerCount - 1).coerceAtLeast(0)
        }
    }

    @JvmStatic
    fun hasObserver(): Boolean = synchronized(observerLock) { observerCount > 0 }

    @JvmStatic
    fun publish(value: LaunchResult.Failure) {
        current.value = value
    }

    /** 仅在存在常驻界面消费者时写入总线，避免无主界面路径（如桌面快捷方式冷启动）遗留陈旧错误。 */
    @JvmStatic
    fun publishIfObserved(value: LaunchResult.Failure): Boolean =
        synchronized(observerLock) {
            if (observerCount <= 0) return false
            current.value = value
            true
        }

    /**
     * 分发转发失败等外部异步启动失败：
     * - 有常驻界面观察者：写入总线（若当前处于锁定状态，由消费端等待解锁后再展示一次）；
     * - 无常驻观察者且当前已锁定：保留在总线中，避免 NoticeCenter 抑制 AppNotice 后丢失失败状态；
     * - 无常驻观察者且未锁定：不写入总线，交由 [showNotice] 即时提示；若在提示真正展示前进入锁定而被抑制，
     *   通过 `onSuppressedWhileLocked` 回调回写总线，待解锁后由可显示提示的界面反馈一次。
     */
    @JvmStatic
    fun dispatchOrFallback(
        value: LaunchResult.Failure,
        isLocked: () -> Boolean,
        showNotice: (onSuppressedWhileLocked: () -> Unit) -> Unit,
    ) {
        if (publishIfObserved(value)) return
        if (isLocked()) {
            publish(value)
            return
        }
        showNotice {
            publish(value)
        }
    }

    /** 原子消费当前待反馈的启动失败，避免重复提示。 */
    @JvmStatic
    fun consumePending(): LaunchResult.Failure? = current.getAndUpdate { null }

    @JvmStatic
    fun clear() {
        current.value = null
    }
}
