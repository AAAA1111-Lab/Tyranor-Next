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
import java.security.MessageDigest
import java.util.Locale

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
        assertEquals(1L, module.minimumVersionCode)
        assertEquals(ExternalEngineErrorCode.PACKAGE_OUTDATED, ExternalEngineLauncher.versionCodeError(0L, module))
        assertNull(ExternalEngineLauncher.versionCodeError(1L, module))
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
    fun computesGameKeyMatchingHostAlgorithm() {
        val path = "/storage/emulated/0/TYN-Minori/eden"
        val expectedDigest = MessageDigest.getInstance("SHA-256")
            .digest("eden\u0000$path".toByteArray(Charsets.UTF_8))
        val expectedKey = (0 until 12).joinToString("") { index ->
            "%02x".format(Locale.ROOT, expectedDigest[index].toInt() and 0xFF)
        }

        val actualKey = MinoriExternalEngineModule.gameKeyFor(path)
        assertEquals(24, actualKey.length)
        assertEquals(expectedKey, actualKey)
        assertEquals(expectedKey, MinoriExternalEngineModule.gameKeyFor("$path///"))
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
    fun validatesLaunchDirectoryAndDistinguishesSupportedProfileFromOtherMinoriGames() {
        val edenDir = temporaryFolder.newFolder("eden_ready")
        listOf("scr.paz", "bg.paz", "sys.paz", "bgm.paz", "voice.paz", "se.paz", "mov.paz").forEach { name ->
            edenDir.resolve(name).writeBytes(syntheticV1Paz("eden_main", xorKey = 0xAA, indexSize = 64, bodyBytes = 64))
        }
        val otherMinoriDir = temporaryFolder.newFolder("other_minori_game")
        listOf("scr.paz", "bg.paz", "sys.paz").forEach { name ->
            otherMinoriDir.resolve(name).writeBytes(syntheticV1Paz("supipara", xorKey = 0x55, indexSize = 64, bodyBytes = 64))
        }
        val regularFile = temporaryFolder.newFile("not_a_dir.paz")
        val missingDir = temporaryFolder.root.resolve("does_not_exist")

        assertEquals("eden", MinoriHostProfiles.resolveSupportedProfile(edenDir))
        assertNull(MinoriHostProfiles.resolveSupportedProfile(otherMinoriDir))

        assertNull(MinoriExternalEngineModule.validateGameDirectoryForLaunch(edenDir.path))
        val unsupportedResult = MinoriExternalEngineModule.validateGameDirectoryForLaunch(otherMinoriDir.path)
        assertEquals(ExternalEngineErrorCode.PREPARE_FAILED, unsupportedResult?.error)
        assertEquals(com.tyranor.next.R.string.external_minori_unsupported_game, unsupportedResult?.messageRes)
        assertEquals(
            ExternalEngineErrorCode.INVALID_GAME_PATH,
            MinoriExternalEngineModule.validateGameDirectoryForLaunch("")?.error,
        )
        assertEquals(
            ExternalEngineErrorCode.INVALID_GAME_PATH,
            MinoriExternalEngineModule.validateGameDirectoryForLaunch(regularFile.path)?.error,
        )
        assertEquals(
            ExternalEngineErrorCode.INVALID_GAME_PATH,
            MinoriExternalEngineModule.validateGameDirectoryForLaunch(missingDir.path)?.error,
        )
        assertEquals(
            ExternalEngineErrorCode.INVALID_GAME_PATH,
            MinoriExternalEngineModule.validateGameDirectoryForLaunch("/storage/emulated/0/Android/data/foo")?.error,
        )
    }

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

    @Test
    fun computesGameKeyWithUnicodePath() {
        val path = "/storage/emulated/0/游戏/eden* 中文版"
        val expectedDigest = MessageDigest.getInstance("SHA-256")
            .digest("eden\u0000$path".toByteArray(Charsets.UTF_8))
        val expectedKey = (0 until 12).joinToString("") { index ->
            "%02x".format(Locale.ROOT, expectedDigest[index].toInt() and 0xFF)
        }
        assertEquals(expectedKey, MinoriExternalEngineModule.gameKeyFor(path))
    }

    @Test
    fun buildsLaunchIntentSpecMatchingHostContract() {
        val gameDir = temporaryFolder.newFolder("eden")
        val canonicalPath = gameDir.canonicalFile.path
        val longTitle = "e".repeat(250)
        val request = ExternalEngineLaunchRequest(
            game = ScanGame(
                title = "  $longTitle  ",
                uri = gameDir.toURI().toString(),
                engine = EngineType.MINORI,
                launchTarget = EngineScanner.LAUNCH_TARGET_GAME_DIR,
                externalModuleAlias = MinoriExternalEngineModule.defaultAlias,
            ),
            gameDirectoryPath = "${gameDir.path}/",
        )

        val spec = MinoriExternalEngineModule.buildLaunchIntentSpec(request)
        assertEquals("com.tyranor.next.minori.action.RUN", spec.action)
        assertEquals("com.tyranor.next.minori", spec.packageName)
        assertEquals("com.tyranor.next.minori.MinoriLaunchActivity", spec.launchActivity)
        assertEquals(canonicalPath, spec.extras["com.tyranor.next.minori.extra.GAME_DIR"])
        assertEquals(
            MinoriExternalEngineModule.gameKeyFor(canonicalPath, "eden"),
            spec.extras["com.tyranor.next.minori.extra.GAME_KEY"],
        )
        assertEquals("eden", spec.extras["com.tyranor.next.minori.extra.PROFILE"])
        assertEquals("auto", spec.extras["com.tyranor.next.minori.extra.LANGUAGE"])
        assertEquals("e".repeat(200), spec.extras["com.tyranor.next.minori.extra.TITLE"])
    }

    @Test
    fun omitsBlankTitleFromLaunchIntentSpec() {
        val gameDir = temporaryFolder.newFolder("eden_blank_title")
        val request = ExternalEngineLaunchRequest(
            game = ScanGame(
                title = "   ",
                uri = gameDir.toURI().toString(),
                engine = EngineType.MINORI,
                launchTarget = EngineScanner.LAUNCH_TARGET_GAME_DIR,
            ),
            gameDirectoryPath = gameDir.path,
        )

        val spec = MinoriExternalEngineModule.buildLaunchIntentSpec(request)
        assertFalse(spec.extras.containsKey("com.tyranor.next.minori.extra.TITLE"))
    }
}
