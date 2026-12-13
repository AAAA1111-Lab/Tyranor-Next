package com.tyranor.next.core.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import com.core.engine.EnginePlayerOrientation
import com.tyranor.next.core.engine.external.ExternalEngineContract
import com.tyranor.next.testing.InMemoryPreferencesContext
import com.tyranor.next.testing.InMemorySharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 播放器启动方向枚举与 [AppSettingsStore] 读写的纯 JVM 回归测试。
 */
class PlayerLaunchOrientationTest {
    private val context = InMemoryPreferencesContext()

    @After
    fun resetState() {
        AppSettingsStore.initPlayerLaunchOrientation(InMemoryPreferencesContext())
    }

    @Test
    fun unknownOrMissingValueFallsBackToAuto() {
        for (raw in listOf(null, "", "portrait", "reverse_portrait", "sensor_landscape", "LANDSCAPE")) {
            assertEquals(PlayerLaunchOrientation.AUTO, PlayerLaunchOrientation.fromStorage(raw))
        }
    }

    @Test
    fun storedValuesAreStableAndRoundTrip() {
        assertEquals("player_launch_orientation", AppSettingsStore.KEY_PLAYER_LAUNCH_ORIENTATION)
        assertEquals("auto", PlayerLaunchOrientation.AUTO.storageValue)
        assertEquals("landscape", PlayerLaunchOrientation.LANDSCAPE.storageValue)
        assertEquals("reverse_landscape", PlayerLaunchOrientation.REVERSE_LANDSCAPE.storageValue)
        PlayerLaunchOrientation.entries.forEach { mode ->
            assertEquals(mode, PlayerLaunchOrientation.fromStorage(mode.storageValue))
        }
    }

    @Test
    fun activityOrientationMappingMatchesSingleLandscapeContract() {
        assertNull(PlayerLaunchOrientation.AUTO.fixedActivityOrientation)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, PlayerLaunchOrientation.LANDSCAPE.fixedActivityOrientation)
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            PlayerLaunchOrientation.REVERSE_LANDSCAPE.fixedActivityOrientation,
        )
        PlayerLaunchOrientation.entries.mapNotNull { it.fixedActivityOrientation }.forEach { orientation ->
            assertEquals(orientation, EnginePlayerOrientation.normalizeLandscapeOrientation(orientation))
            assertEquals(orientation, ExternalEngineContract.normalizeOrientation(orientation))
        }
    }

    @Test
    fun storeDefaultsPersistsReloadsAndRecoversFromWrongValueType() {
        assertEquals(PlayerLaunchOrientation.AUTO, AppSettingsStore.getPlayerLaunchOrientation(context))
        assertEquals(PlayerLaunchOrientation.AUTO, AppSettingsStore.initPlayerLaunchOrientation(context))
        assertEquals(PlayerLaunchOrientation.AUTO, AppSettingsStore.playerLaunchOrientationState.value)

        AppSettingsStore.setPlayerLaunchOrientation(context, PlayerLaunchOrientation.REVERSE_LANDSCAPE)
        assertEquals(PlayerLaunchOrientation.REVERSE_LANDSCAPE, AppSettingsStore.getPlayerLaunchOrientation(context))
        assertEquals(PlayerLaunchOrientation.REVERSE_LANDSCAPE, AppSettingsStore.playerLaunchOrientationState.value)
        assertEquals(
            "reverse_landscape",
            context.prefSnapshot(AppStorageNames.APP_SETTINGS_PREFS)[AppSettingsStore.KEY_PLAYER_LAUNCH_ORIENTATION],
        )

        resetState()
        assertEquals(PlayerLaunchOrientation.AUTO, AppSettingsStore.playerLaunchOrientationState.value)
        assertEquals(PlayerLaunchOrientation.REVERSE_LANDSCAPE, AppSettingsStore.initPlayerLaunchOrientation(context))
        assertEquals(PlayerLaunchOrientation.REVERSE_LANDSCAPE, AppSettingsStore.playerLaunchOrientationState.value)

        val delegate = InMemorySharedPreferences()
        val throwingPrefs = object : SharedPreferences by delegate {
            override fun getString(key: String, defValue: String?): String? {
                if (key == AppSettingsStore.KEY_PLAYER_LAUNCH_ORIENTATION) {
                    throw ClassCastException("simulated non-string entry")
                }
                return delegate.getString(key, defValue)
            }
        }
        val corruptedContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = throwingPrefs
        }
        assertEquals(PlayerLaunchOrientation.AUTO, AppSettingsStore.getPlayerLaunchOrientation(corruptedContext))
        assertEquals(PlayerLaunchOrientation.AUTO, AppSettingsStore.initPlayerLaunchOrientation(corruptedContext))
        assertEquals(PlayerLaunchOrientation.AUTO, AppSettingsStore.playerLaunchOrientationState.value)
    }
}
