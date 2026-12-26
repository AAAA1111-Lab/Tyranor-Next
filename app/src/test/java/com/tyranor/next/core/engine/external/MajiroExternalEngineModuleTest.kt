package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.game.storage.GameOverridePartitions
import com.tyranor.next.core.settings.MajiroSettings
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.ui.settings.EngineSettingsKind
import com.tyranor.next.ui.settings.engineSettingsKindOf
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MajiroExternalEngineModuleTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun dispatchPreservesLegacyFlagsAndOnlyAddsMissingGraphicsFields() {
        val graphics = com.tyranor.next.core.engine.graphics.GraphicsLaunchPolicy.disabledExtras()
        assertEquals(5, graphics.size)
        for (module in ExternalEngineModuleRegistry.modules) {
            val standard = module.engine in setOf(
                EngineType.MAJIRO,
                EngineType.N2SYSTEM,
                EngineType.AI5WIN,
                EngineType.QLIE,
            )
            assertEquals(if (standard) 0x10000000 else 0x10000003, ExternalEngineLauncher.dispatchFlags(module))
            val present = setOf(graphics.keys.first())
            assertEquals(if (standard) emptyMap() else graphics - present,
                ExternalEngineLauncher.dispatchGraphics(module, present))
        }
    }

    @Test
    fun blocksStandardModulesBeforeAndroid11() {
        for (module in ExternalEngineModuleRegistry.modules) {
            for (sdk in 26..30) {
                assertEquals(module.engine in setOf(EngineType.MAJIRO, EngineType.N2SYSTEM) && sdk < 30, module.unsupportedSystemMessage(sdk) != null)
            }
        }
    }

    @Test
    fun registersModuleWithPublishedHostContract() {
        val module = MajiroExternalEngineModule
        assertSame(module, ExternalEngineModuleRegistry.moduleForEngine(EngineType.MAJIRO))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias(EngineScanner.MAJIRO_MODULE_ALIAS))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("external.majiro"))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("com.tyranor.next.majiro"))
        assertTrue(ExternalEngineModuleRegistry.isExternalEngine(EngineType.MAJIRO))
        assertTrue(ExternalEngineModuleRegistry.isRegisteredPackage("com.tyranor.next.majiro"))
        assertEquals(EngineSettingsKind.MAJIRO, engineSettingsKindOf(EngineType.MAJIRO))

        assertEquals("com.tyranor.next.majiro", module.packageName)
        assertEquals("com.tyranor.next.majiro.action.RUN", module.action)
        assertEquals("com.tyranor.next.majiro.MajiroLaunchActivity", MajiroHostContract.LAUNCH_ACTIVITY)
        assertEquals(3L, module.minimumVersionCode)
        assertEquals(ExternalEngineErrorCode.PACKAGE_OUTDATED, ExternalEngineLauncher.versionCodeError(2L, module))
        assertNull(ExternalEngineLauncher.versionCodeError(3L, module))
        assertEquals(
            "https://github.com/SIRENA-Core/Tyranor-Next-Majiro/releases/latest/download/Tyranor-Next-Majiro.apk",
            module.installUrl,
        )
        val release = JSONObject("""{"tag_name":"v0.1.0","assets":[{"name":"Tyranor-Next-Majiro.apk"}]}""")
        assertEquals("0.1.0", ExternalEngineUpdateChecker.versionFromRelease(module.distribution.source, release))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(module.distribution.source, JSONObject("""{"message":"Not Found"}""")))
        assertTrue(GameSaveManager.supportsFileSaves(EngineType.MAJIRO, 36))
    }

    @Test
    fun sendsExactlySevenStandardKeysAndNoLegacySettings() {
        val root = temporaryFolder.newFolder("game")
        val module = MajiroExternalEngineModule
        val spec = module.buildLaunchIntentSpec(request(root.path, " Sample "), "en-US")
        assertEquals("com.tyranor.next.majiro.MajiroLaunchActivity", spec.launchActivity)
        assertEquals(module.action, spec.action)
        assertEquals(module.packageName, spec.packageName)
        val prefix = "com.tyranor.next.extra."
        assertEquals(7, spec.extras.size)
        assertEquals(1, spec.extras[prefix + "PROTOCOL_VERSION"])
        assertEquals("majiro", spec.extras[prefix + "ENGINE"])
        assertEquals(root.path, spec.extras[prefix + "GAME_ID"])
        assertEquals("Sample", spec.extras[prefix + "GAME_NAME"])
        assertEquals(root.canonicalPath, spec.extras[prefix + "GAME_DIR"])
        assertEquals("en-US", spec.extras[prefix + "LOCALE"])
        assertEquals("""{"gameLanguage":"auto"}""", spec.extras[prefix + "SETTINGS_JSON"])
        val long = module.buildLaunchIntentSpec(request(root.path, "a".repeat(201)), "ja")
        assertEquals("", long.extras[prefix + "GAME_NAME"])
    }

    @Test
    fun ignoresInvalidFieldsAndAppliesOnlySupportedOverrides() {
        val overrides = JSONObject(
            """{"gameLanguage":"zh-CN","textSpeed":80,"bgmVolume":250,"quickBar":false,"seVolume":"5"}""",
        )
        val blob = JSONObject().put(GameOverridePartitions.KEY_MAJIRO_SETTINGS, overrides)
        val stored = GameOverridePartitions.assemble(GameOverridePartitions.split("game", blob, 1L))
        val global = MajiroSettings("ja", 30, 0, 65)
        val resolved = PerGameSettingsStore.toMajiroOverride(stored).withFallback(global)
        val launch = MajiroExternalEngineModule.buildLaunchIntentSpec(request(temporaryFolder.root.path), "ja", resolved)
        val json = JSONObject(launch.extras["com.tyranor.next.extra.SETTINGS_JSON"] as String)
        assertEquals(4, json.length())
        assertEquals("zh-CN", json.getString("gameLanguage"))
        assertEquals(100, json.getInt("bgmVolume"))
        assertEquals(0, json.getInt("voiceVolume"))
        assertEquals(65, json.getInt("seVolume"))
        assertEquals(MajiroSettings(), MajiroSettings.fromStoredJson("bad"))
        assertNull(MajiroSettings.fromStoredJson("""{"gameLanguage":"en"}""").gameLanguage)
        assertEquals(global, MajiroSettings.fromStoredJson(global.toJson().toString()))
    }

    @Test
    fun rejectsRestrictedOrUnresolvableDirectories() {
        val module = MajiroExternalEngineModule
        for (path in listOf("", "/", "content://tree", "a", "/storage/a/../game", "/storage/Android/data/a",
            "/storage/Android/OBB", "/storage/missing/dir")) {
            assertFalse(module.validateGameDirectoryForLaunch(path) == null)
        }
    }

    private fun request(path: String, title: String = "") = ExternalEngineLaunchRequest(
        game = ScanGame(
            title = title,
            uri = path,
            engine = EngineType.MAJIRO,
            launchTarget = EngineScanner.LAUNCH_TARGET_GAME_DIR,
            externalModuleAlias = MajiroExternalEngineModule.defaultAlias,
        ),
        gameDirectoryPath = path,
    )
}
