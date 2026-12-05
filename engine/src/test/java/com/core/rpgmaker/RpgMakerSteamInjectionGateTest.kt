package com.core.rpgmaker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Steam 兼容层的注入前提（[RpgMakerActivity.shouldInjectSteamCompat]）。
 *
 * 这条不变量的代价不对称：漏注入只是「开关开了没效果」，误注入却会在**降级构建**
 * （v2 垫片资产缺失）里只装 base+v1 却广播「这是桌面环境」——插件走进桌面 fs 分支
 * 却拿到空桩，正是 v1 被排除的原因。所以要求 v2 垫片**确实已加入注入列表**，
 * 而不只是「会话版本是 v2」。
 */
class RpgMakerSteamInjectionGateTest {

    private val basePolyfill = "__tyranor__/nwjs_polyfill.js"
    private val v1Polyfill = "__tyranor__/nwjs_polyfill_v1.js"
    private val v2Polyfill = "__tyranor__/nwjs_polyfill_v2.js"

    @Test
    fun injectsForV2SessionWhenTheV2ShimIsActuallyPresent() {
        assertTrue(
            RpgMakerActivity.shouldInjectSteamCompat(
                steamEnabled = true,
                v2Session = true,
                polyfillResourceKeys = listOf(basePolyfill, v1Polyfill, v2Polyfill),
            ),
        )
    }

    /** v2 垫片资产缺失（打包回归）：只剩 base+v1，此时不得广播桌面环境。 */
    @Test
    fun skipsWhenTheV2ShimAssetIsMissing() {
        assertFalse(
            RpgMakerActivity.shouldInjectSteamCompat(
                steamEnabled = true,
                v2Session = true,
                polyfillResourceKeys = listOf(basePolyfill, v1Polyfill),
            ),
        )
        assertFalse(
            RpgMakerActivity.shouldInjectSteamCompat(
                steamEnabled = true,
                v2Session = true,
                polyfillResourceKeys = listOf(basePolyfill),
            ),
        )
    }

    @Test
    fun skipsWhenBasePolyfillsWereAbandoned() {
        assertFalse(
            RpgMakerActivity.shouldInjectSteamCompat(
                steamEnabled = true,
                v2Session = true,
                polyfillResourceKeys = emptyList(),
            ),
        )
    }

    /** v1 会话没有真 fs 桥，即使开关打开也不注入。 */
    @Test
    fun skipsForV1Sessions() {
        assertFalse(
            RpgMakerActivity.shouldInjectSteamCompat(
                steamEnabled = true,
                v2Session = false,
                polyfillResourceKeys = listOf(basePolyfill, v1Polyfill, v2Polyfill),
            ),
        )
    }

    @Test
    fun skipsWhenTheSwitchIsOff() {
        assertFalse(
            RpgMakerActivity.shouldInjectSteamCompat(
                steamEnabled = false,
                v2Session = true,
                polyfillResourceKeys = listOf(basePolyfill, v1Polyfill, v2Polyfill),
            ),
        )
    }
}
