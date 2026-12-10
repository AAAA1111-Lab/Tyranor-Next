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

class MinoriExternalEngineModuleTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun registersModuleWithPublishedHostContract() {
        val module = MinoriExternalEngineModule
        assertSame(module, ExternalEngineModuleRegistry.moduleForEngine(EngineType.MINORI))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("internal.minori"))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("external.minori"))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("com.tyranor.next.minori"))
        assertTrue(ExternalEngineModuleRegistry.isExternalEngine(EngineType.MINORI))
        assertTrue(ExternalEngineModuleRegistry.isRegisteredPackage("com.tyranor.next.minori"))
        assertNull(engineSettingsKindOf(EngineType.MINORI))

        assertEquals("com.tyranor.next.minori", module.packageName)
        assertEquals("com.tyranor.next.minori.action.RUN", module.action)
        assertEquals("com.tyranor.next.minori.MinoriLaunchActivity", MinoriHostContract.LAUNCH_ACTIVITY)
        assertEquals(2L, module.minimumVersionCode)
        assertEquals(ExternalEngineErrorCode.PACKAGE_OUTDATED, ExternalEngineLauncher.versionCodeError(1L, module))
        assertNull(ExternalEngineLauncher.versionCodeError(2L, module))
        assertEquals(
            "https://github.com/SIRENA-Core/Tyranor-Next-Minori/releases/latest/download/Tyranor-Next-Minori.apk",
            module.installUrl,
        )
        val release = JSONObject("""{"tag_name":"v0.1.0","assets":[{"name":"Tyranor-Next-Minori.apk"}]}""")
        assertEquals("0.1.0", ExternalEngineUpdateChecker.versionFromRelease(module.updateSource, release))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(module.updateSource, JSONObject("""{"message":"Not Found"}""")))
        assertFalse(GameSaveManager.supportsFileSaves(EngineType.MINORI, 36))
    }

    @Test
    fun validatesSharedAbsolutePathAndRejectsRestrictedDirectories() {
        val module = MinoriExternalEngineModule
        assertTrue(module.isValidGameDirectory("/storage/emulated/0/TYN-Minori/eden"))
        assertFalse(module.isValidGameDirectory(""))
        assertFalse(module.isValidGameDirectory("/"))
        assertFalse(module.isValidGameDirectory("content://example/tree/path"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/../eden"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/./eden"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/eden\u0000"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/eden\n"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/Android/data"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/android/DATA/com.tyranor.next.minori/files"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/ANDROID/Obb/com.tyranor.next.minori"))

        assertEquals("/", module.normalizeGameDirectory("///"))
        assertEquals("C:\\", module.normalizeGameDirectory("C:\\\\\\"))
        assertEquals("/storage/emulated/0/eden ", module.normalizeGameDirectory("/storage/emulated/0/eden ///"))
    }

    @Test
    fun launchesAnyMinoriTitleWithAutoProfile() {
        // eden、夏空的英仙座、未收录前缀：主 App 都放行并交给宿主解析。
        listOf("eden_main" to 0xAA, "perseus" to 0x87, "supipara" to 0x55).forEach { (prefix, xorKey) ->
            val dir = temporaryFolder.newFolder("game_$prefix")
            listOf("scr.paz", "bg.paz", "sys.paz").forEach { name ->
                dir.resolve(name).writeBytes(syntheticV1Paz(prefix, xorKey, indexSize = 64, bodyBytes = 64))
            }
            assertNull(MinoriExternalEngineModule.validateGameDirectoryForLaunch(dir.path))

            val spec = MinoriExternalEngineModule.buildLaunchIntentSpec(request(dir.path, title = prefix))
            assertEquals("com.tyranor.next.minori.action.RUN", spec.action)
            assertEquals("com.tyranor.next.minori", spec.packageName)
            assertEquals("com.tyranor.next.minori.MinoriLaunchActivity", spec.launchActivity)
            assertEquals(
                mapOf(
                    "com.tyranor.next.minori.extra.GAME_DIR" to dir.canonicalFile.path,
                    "com.tyranor.next.minori.extra.PROFILE" to "auto",
                    "com.tyranor.next.minori.extra.LANGUAGE" to "auto",
                    "com.tyranor.next.minori.extra.TITLE" to prefix,
                ),
                spec.extras,
            )
        }
    }

    @Test
    fun passesSelectedLanguageAndFallsBackToAuto() {
        val dir = temporaryFolder.newFolder("language")
        mapOf(null to "auto", "ja" to "ja", "zh-CN" to "zh-CN", "fr" to "auto").forEach { (selected, expected) ->
            val spec = MinoriExternalEngineModule.buildLaunchIntentSpec(request(dir.path), selected)
            assertEquals(expected, spec.extras["com.tyranor.next.minori.extra.LANGUAGE"])
        }
    }

    @Test
    fun rejectsInvalidLaunchDirectories() {
        val regularFile = temporaryFolder.newFile("not_a_dir.paz")
        listOf(
            "",
            regularFile.path,
            temporaryFolder.root.resolve("does_not_exist").path,
            "/storage/emulated/0/Android/data/foo",
        ).forEach { path ->
            assertEquals(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                MinoriExternalEngineModule.validateGameDirectoryForLaunch(path)?.error,
            )
        }
    }

    @Test
    fun trimsAndTruncatesTitleAndOmitsBlankTitle() {
        val dir = temporaryFolder.newFolder("titles")
        val long = MinoriExternalEngineModule.buildLaunchIntentSpec(request("${dir.path}/", "  ${"e".repeat(250)}  "))
        assertEquals("e".repeat(200), long.extras["com.tyranor.next.minori.extra.TITLE"])
        assertEquals(dir.canonicalFile.path, long.extras["com.tyranor.next.minori.extra.GAME_DIR"])
        val blank = MinoriExternalEngineModule.buildLaunchIntentSpec(request(dir.path, "   "))
        assertFalse(blank.extras.containsKey("com.tyranor.next.minori.extra.TITLE"))
    }

    private fun request(path: String, title: String = "") = ExternalEngineLaunchRequest(
        game = ScanGame(
            title = title,
            uri = path,
            engine = EngineType.MINORI,
            launchTarget = EngineScanner.LAUNCH_TARGET_GAME_DIR,
            externalModuleAlias = MinoriExternalEngineModule.defaultAlias,
        ),
        gameDirectoryPath = path,
    )

    private fun syntheticV1Paz(prefix: String, xorKey: Int, indexSize: Int, bodyBytes: Int): ByteArray {
        val header = ByteArray(36)
        val prefixBytes = prefix.toByteArray(Charsets.US_ASCII)
        System.arraycopy(prefixBytes, 0, header, 0, minOf(prefixBytes.size, 31))
        header[32] = (indexSize and 0xFF).toByte()
        header[33] = ((indexSize ushr 8) and 0xFF).toByte()
        header[34] = ((indexSize ushr 16) and 0xFF).toByte()
        header[35] = ((indexSize ushr 24) and 0xFF).toByte()
        for (i in header.indices) {
            header[i] = ((header[i].toInt() and 0xFF) xor xorKey).toByte()
        }
        return header + ByteArray(bodyBytes)
    }
}
