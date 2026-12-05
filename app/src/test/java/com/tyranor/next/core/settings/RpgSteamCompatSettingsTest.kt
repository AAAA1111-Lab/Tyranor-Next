package com.tyranor.next.core.settings

import com.tyranor.next.core.game.storage.GameOverridePartitions
import com.tyranor.next.core.game.storage.GameOverridePartitions.KEY_RPG_STEAM_COMPAT
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RPG Maker MV/MZ 通用的「Steam 客户端兼容」设置：键字面量、默认值、分区登记与持久化往返。
 *
 * 行为边界（由 engine 模块覆盖，这里不重复）：
 * - 兼容层本体与时序：`engine/src/test/js/rpg-steam-compat.harness.js`；
 * - App ID 解析、会话脚本拼装与 earlyHtml 顺序：`com.core.rpgmaker.RpgSteamCompatTest`
 *   与 `com.core.rpgmaker.RpgMakerEarlyHtmlTest`；
 * - 三级合并规则本身：`EffectiveEngineSettingsTest` / `MzSettingsKeysTest` 已覆盖，
 *   本开关与它们共用 `resolveBool`，不再重复断言。
 *
 * 这里只守住本开关特有的两件事：四层键是同字面量、以及「显式 false」经分区往返后
 * 仍是 false（被吞成 null 就变成「跟随全局」，等于用户关不掉）。
 */
class RpgSteamCompatSettingsTest {

    @Test
    fun globalPerGameAndPartitionKeysShareTheLiteral() {
        assertEquals(EngineSettingsStore.KEY_RPG_STEAM_COMPAT, PerGameSettingsStore.F_RPG_STEAM_COMPAT)
        assertEquals(EngineSettingsStore.KEY_RPG_STEAM_COMPAT, KEY_RPG_STEAM_COMPAT)
        assertEquals("rpg_steam_compat", EngineSettingsStore.KEY_RPG_STEAM_COMPAT)
    }

    /** 显式登记在 tyrano（RPG Maker 会话）分区：不靠「未识别键兜底」那条 else 路径。 */
    @Test
    fun partitionIsRegisteredExplicitly() {
        assertTrue(KEY_RPG_STEAM_COMPAT in GameOverridePartitions.TYRANO_KEYS)
    }

    @Test
    fun defaultIsOff() {
        assertFalse(EngineSettingsStore.RPG_STEAM_COMPAT_DEFAULT)
    }

    @Test
    fun explicitFalseSurvivesThePartitionRoundTrip() {
        val stored = GameOverridePartitions.assemble(
            GameOverridePartitions.split(
                "game://rpg",
                JSONObject().put(PerGameSettingsStore.F_RPG_STEAM_COMPAT, false),
                1L,
            ),
        )
        assertTrue("键必须还在分区里", stored.has(PerGameSettingsStore.F_RPG_STEAM_COMPAT))
        assertEquals(false, overrideBool(stored, PerGameSettingsStore.F_RPG_STEAM_COMPAT))
        // 未设置 = 跟随全局（不能读成 false）
        val empty = GameOverridePartitions.assemble(
            GameOverridePartitions.split("game://rpg", JSONObject(), 1L),
        )
        assertNull(overrideBool(empty, PerGameSettingsStore.F_RPG_STEAM_COMPAT))
    }
}
