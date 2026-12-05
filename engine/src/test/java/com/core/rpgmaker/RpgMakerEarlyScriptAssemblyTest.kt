package com.core.rpgmaker

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 装配顺序（[assembleEarlyScripts]）：Steam 兼容层必须排在**所有** polyfill 之后。
 *
 * 这条不变量在 JVM 与 JS 侧都没有别的地方覆盖：`buildRpgEarlyHtml` 只忠实反映传入的
 * 列表，而 v2 垫片会重写 `window.require`——兼容层排到前面就会被静默覆盖，
 * `require('greenworks')` 拿不到替身（表现为「开关打开了但门槛仍失败」）。
 */
class RpgMakerEarlyScriptAssemblyTest {

    private val base = PolyfillScript(NWJS_POLYFILL_RESOURCE_KEY, "window.__tyranorNwPolyfill", ByteArray(0))
    private val v2 = PolyfillScript(NWJS_POLYFILL_V2_RESOURCE_KEY, "window.__tyranorNwPolyfillV2", ByteArray(0))
    private val steam = PolyfillScript("__tyranor__/steam_compat.js", "window.__tyranorSteamCompatReady", ByteArray(0))

    @Test
    fun steamScriptIsAppendedAfterEveryPolyfill() {
        val keys = assembleEarlyScripts(listOf(base, v2), steam).map { it.resourceKey }
        assertEquals(
            listOf(NWJS_POLYFILL_RESOURCE_KEY, NWJS_POLYFILL_V2_RESOURCE_KEY, "__tyranor__/steam_compat.js"),
            keys,
        )
    }

    @Test
    fun absentSteamScriptLeavesThePolyfillOrderUntouched() {
        val keys = assembleEarlyScripts(listOf(base, v2), null).map { it.resourceKey }
        assertEquals(listOf(NWJS_POLYFILL_RESOURCE_KEY, NWJS_POLYFILL_V2_RESOURCE_KEY), keys)
    }
}
