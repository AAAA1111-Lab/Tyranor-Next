package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.game.storage.GameOverridePartitions
import com.tyranor.next.core.settings.N2SystemSettings
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.ui.settings.EngineSettingsKind
import com.tyranor.next.ui.settings.engineSettingsKindOf
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class N2SystemExternalEngineModuleTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun tryingAnUnverifiedGameStillDispatchesTheDirectoryAndSettings() {
        val dir = temp.newFolder()
        for (name in listOf("nss.npa", "cg.npa", "system.npa")) dir.resolve(name).createNewFile()
        val found = EngineScanner.detectEngine(dir)
        assertEquals(true, found.unsupported)
        val module = ExternalEngineModuleRegistry.moduleForAlias(requireNotNull(found.externalModuleAlias))
        assertSame(N2SystemExternalEngineModule, module)
        val request = ExternalEngineLaunchRequest(
            game = ScanGame(
                title = "Example", uri = "game-id", engine = found.engine,
                launchTarget = found.launchTarget, externalModuleAlias = found.externalModuleAlias,
            ),
            gameDirectoryPath = dir.canonicalPath,
        )
        val spec = N2SystemExternalEngineModule.buildLaunchIntentSpec(request, "en", N2SystemSettings(fpsLimit = 30))
        assertEquals(dir.canonicalPath, spec.extras[N2SystemHostContract.EXTRA_GAME_DIR])
        val settings = JSONObject(spec.extras.getValue(N2SystemHostContract.EXTRA_SETTINGS_JSON) as String)
        assertEquals(30, settings.getInt("fpsLimit"))
        assertEquals(7, spec.extras.size)
    }

    @Test
    fun registeredModuleBuildsExplicitStandardIntent() {
        val module = N2SystemExternalEngineModule
        assertSame(module, ExternalEngineModuleRegistry.moduleForEngine(EngineType.N2SYSTEM))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias(EngineScanner.N2SYSTEM_MODULE_ALIAS))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("external.n2system"))
        val dir = File("games/n2").canonicalPath
        val request = ExternalEngineLaunchRequest(
            game = ScanGame(
                title = "Test", uri = "game-id", engine = EngineType.N2SYSTEM,
                launchTarget = EngineScanner.LAUNCH_TARGET_GAME_DIR, externalModuleAlias = module.defaultAlias,
            ),
            gameDirectoryPath = dir,
        )
        val spec = module.buildLaunchIntentSpec(request, "ja")
        assertEquals("com.tyranor.next.n2system", spec.packageName)
        assertEquals("com.tyranor.next.n2system.N2SystemLaunchActivity", spec.launchActivity)
        assertEquals("com.tyranor.next.n2system.action.RUN", spec.action)
        assertEquals(mapOf(
            "PROTOCOL_VERSION" to 1, "ENGINE" to "n2system", "GAME_DIR" to dir,
            "GAME_ID" to "game-id", "GAME_NAME" to "Test", "LOCALE" to "ja", "SETTINGS_JSON" to N2SystemSettings.Defaults.toJson().toString(),
        ).mapKeys { "com.tyranor.next.extra.${it.key}" }, spec.extras)
        assertEquals(EngineSettingsKind.N2SYSTEM, engineSettingsKindOf(EngineType.N2SYSTEM))
        val custom = N2SystemSettings(true, 45, true, "gles")
        val launch = module.buildLaunchIntentSpec(request, "ja", custom)
        val json = JSONObject(launch.extras.getValue(N2SystemHostContract.EXTRA_SETTINGS_JSON) as String)
        assertEquals(4, json.length())
        assertEquals(true, json.get("stretch"))
        assertEquals(45, json.get("fpsLimit"))
        assertEquals(true, json.get("swapConfirmCancel"))
        assertEquals("gles", json.get("renderBackend"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0"))
        assertFalse(module.isValidGameDirectory("content://tree/game"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/Android/obb/game"))
    }

    @Test
    fun storedSettingsMergeWithoutLosingFalseOrUnspecifiedFields() {
        val global = N2SystemSettings(true, 30, true, "gles")
        assertEquals(global, N2SystemSettings.fromStoredJson(global.toJson().toString()))
        val blob = JSONObject().put(GameOverridePartitions.KEY_N2SYSTEM_SETTINGS, N2SystemSettings(false, 15).toJson())
        val merged = PerGameSettingsStore.toN2SystemOverride(blob).withFallback(global)
        assertEquals(N2SystemSettings(false, 15, true, "gles"), merged)
        assertEquals(0, N2SystemSettings().toJson().length())
    }

    @Test
    fun invalidFieldsFallBackIndependently() {
        val defaults = N2SystemSettings(false, 60, false, "auto")
        for (fps in listOf("24", "60.0", "\"45\"")) {
            val raw = """{"stretch":"true","fpsLimit":$fps,"swapConfirmCancel":1,"renderBackend":"AUTO"}"""
            assertEquals(defaults, N2SystemSettings.fromStoredJson(raw).withFallback(N2SystemSettings.Defaults))
        }
        assertEquals(defaults, N2SystemSettings.fromStoredJson("{").withFallback(N2SystemSettings.Defaults))
        assertEquals(N2SystemSettings(true), N2SystemSettings.fromStoredJson("""{"stretch":true,"fpsLimit":24}"""))
    }
}
