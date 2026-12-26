package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.scan.EngineScanner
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

class Ai5ExternalEngineModuleTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun registersModuleWithPublishedHostContract() {
        val module = Ai5ExternalEngineModule
        assertSame(module, ExternalEngineModuleRegistry.moduleForEngine(EngineType.AI5WIN))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias(EngineScanner.AI5WIN_MODULE_ALIAS))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("external.ai5win"))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("external.ai5"))
        assertTrue(ExternalEngineModuleRegistry.isExternalEngine(EngineType.AI5WIN))
        assertTrue(ExternalEngineModuleRegistry.isRegisteredPackage("com.tyranor.next.ai5"))

        assertEquals("com.tyranor.next.ai5", module.packageName)
        assertEquals("com.tyranor.next.action.LAUNCH_AI5", module.action)
        assertEquals("com.tyranor.next.ai5.Ai5LaunchActivity", Ai5HostContract.LAUNCH_ACTIVITY)
        assertEquals(3L, module.minimumVersionCode)
        assertEquals(Ai5HostContract.PUBLISHER_CERT_SHA256, module.publisherCertificateSha256)
        assertEquals(64, Ai5HostContract.PUBLISHER_CERT_SHA256.single().length)
        assertEquals(ExternalEngineErrorCode.PACKAGE_OUTDATED, ExternalEngineLauncher.versionCodeError(2L, module))
        assertNull(ExternalEngineLauncher.versionCodeError(3L, module))
        assertEquals(
            "https://github.com/SIRENA-Core/Tyranor-Next-AI5WIN/releases/latest/download/Tyranor-Next-AI5WIN.apk",
            module.installUrl,
        )
        val release = JSONObject("""{"tag_name":"v0.1.2","assets":[{"name":"Tyranor-Next-AI5WIN.apk"}]}""")
        assertEquals("0.1.2", ExternalEngineUpdateChecker.versionFromRelease(module.distribution.source, release))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(module.distribution.source, JSONObject("""{"message":"Not Found"}""")))
        assertNull(engineSettingsKindOf(EngineType.AI5WIN))
        assertFalse(GameSaveManager.supportsFileSaves(EngineType.AI5WIN, 36))
        for (id in Ai5HostContract.SUPPORTED_GAME_IDS) {
            assertEquals(id, Ai5ExternalEngineModule.launchGameId(id))
        }
    }

    @Test
    fun buildsHostIntentWithDirectoryAndOptionalGameProfile() {
        val dir = temp.newFolder("yuno").canonicalPath
        fun request(target: String, path: String = "$dir/") = ExternalEngineLaunchRequest(
            game = ScanGame(title = "YU-NO", uri = "file://$dir", engine = EngineType.AI5WIN, launchTarget = target),
            gameDirectoryPath = path,
        )
        val yuno = Ai5ExternalEngineModule.buildLaunchIntentSpec(request("yuno"))
        assertEquals("com.tyranor.next.action.LAUNCH_AI5", yuno.action)
        assertEquals("com.tyranor.next.ai5", yuno.packageName)
        assertEquals("com.tyranor.next.ai5.Ai5LaunchActivity", yuno.launchActivity)
        assertEquals(mapOf("GAME_DIR" to dir, "GAME" to "yuno"), yuno.extras)
        assertEquals("yuno-eng", Ai5ExternalEngineModule.buildLaunchIntentSpec(request(" YUNO-ENG ")).extras["GAME"])
        // 旧扫描记录 / 手选目录等非档案值不下发 GAME，交给宿主自行识别。
        assertEquals(mapOf("GAME_DIR" to dir), Ai5ExternalEngineModule.buildLaunchIntentSpec(request("DIR")).extras)
        assertEquals(mapOf("GAME_DIR" to dir), Ai5ExternalEngineModule.buildLaunchIntentSpec(request("")).extras)
        assertEquals(mapOf("GAME_DIR" to dir), Ai5ExternalEngineModule.buildLaunchIntentSpec(request("unknown")).extras)
    }

    @Test
    fun validatesSharedAndHostPrivateDirectories() {
        val module = Ai5ExternalEngineModule
        val dir = temp.newFolder("game")
        // JVM 临时目录不在 /storage 下：宿主目录必须位于共享存储物理路径。
        assertEquals(ExternalEngineErrorCode.INVALID_GAME_PATH, module.validateGameDirectoryForLaunch(dir.canonicalPath)?.error)
        val missing = temp.root.resolve("missing").absolutePath
        assertEquals(ExternalEngineErrorCode.INVALID_GAME_PATH, module.validateGameDirectoryForLaunch(missing)?.error)
        for (path in listOf(
            "", "/", "/storage", "/storage/emulated/0", "games/x", "/storage/a/../game",
            "/storage/game/ ", "/storage/game\n",
            "/storage/emulated/0/Android/data/other.pkg/game",
            "/storage/emulated/0/Android/obb/com.tyranor.next.ai5/game",
        )) {
            assertFalse(path, module.isValidGameDirectory(path))
            assertEquals(path, ExternalEngineErrorCode.INVALID_GAME_PATH, module.validateGameDirectoryForLaunch(path)?.error)
        }
        assertTrue(module.isValidGameDirectory("/storage/emulated/0/Games/AI5"))
        assertTrue(module.isValidGameDirectory("/storage/emulated/0/Android/data/com.tyranor.next.ai5/files/games/yuno"))
    }
}
