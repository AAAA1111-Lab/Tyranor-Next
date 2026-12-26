package com.tyranor.next.core.engine.external

import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.settings.QlieSettings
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class QlieExternalEngineModuleTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun registersModuleWithPublishedHostContract() {
        val module = QlieExternalEngineModule
        assertSame(module, ExternalEngineModuleRegistry.moduleForEngine(EngineType.QLIE))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("internal.qlie"))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("external.qlie"))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("qlie"))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("com.tyranor.next.qlie"))
        assertTrue(ExternalEngineModuleRegistry.isExternalEngine(EngineType.QLIE))
        assertTrue(ExternalEngineModuleRegistry.isRegisteredPackage("com.tyranor.next.qlie"))
        assertEquals(EngineSettingsKind.QLIE, engineSettingsKindOf(EngineType.QLIE))

        assertEquals("com.tyranor.next.qlie", module.packageName)
        assertEquals("com.tyranor.next.qlie.action.RUN", module.action)
        assertEquals("com.tyranor.next.qlie.QlieLaunchActivity", QlieHostContract.LAUNCH_ACTIVITY)
        assertEquals(1L, module.minimumVersionCode)
        assertEquals(QlieHostContract.PUBLISHER_CERT_SHA256, module.publisherCertificateSha256)
        assertEquals(64, QlieHostContract.PUBLISHER_CERT_SHA256.single().length)
        assertFalse(module.grantsLaunchUriPermissions)
        assertFalse(module.acceptsGraphicsExtras)
        assertTrue(module.supportsExitCallback)
        assertTrue(
            ExternalEngineModuleRegistry.modules
                .filter { it != module }
                .none { it.supportsExitCallback },
        )
        assertEquals(ExternalEngineErrorCode.PACKAGE_OUTDATED, ExternalEngineLauncher.versionCodeError(0L, module))
        assertNull(ExternalEngineLauncher.versionCodeError(1L, module))
        assertEquals(
            "https://github.com/SIRENA-Core/Tyranor-Next-QLIE/releases/latest/download/Tyranor-Next-QLIE.apk",
            module.installUrl,
        )
        val release = JSONObject("""{"tag_name":"v0.1.0","assets":[{"name":"Tyranor-Next-QLIE.apk"}]}""")
        assertEquals("0.1.0", ExternalEngineUpdateChecker.versionFromRelease(module.distribution.source, release))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(module.distribution.source, JSONObject("""{"message":"Not Found"}""")))
        for (sdkInt in listOf(28, 29, 30, 35, 36)) {
            assertTrue(GameSaveManager.supportsFileSaves(EngineType.QLIE, sdkInt))
        }
    }

    @Test
    fun validatesSharedAbsolutePathAndRejectsRestrictedDirectories() {
        val module = QlieExternalEngineModule
        assertTrue(module.isValidGameDirectory("/storage/emulated/0/Games/SampleQlie"))
        assertTrue(module.isValidGameDirectory("/storage/1234-5678/Games/SampleQlie"))
        assertFalse(module.isValidGameDirectory(""))
        assertFalse(module.isValidGameDirectory("/"))
        assertFalse(module.isValidGameDirectory("/storage"))
        assertFalse(module.isValidGameDirectory("/storage/"))
        assertFalse(module.isValidGameDirectory("/storage/emulated"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/"))
        assertFalse(module.isValidGameDirectory("/storage//emulated//0"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/10"))
        assertFalse(module.isValidGameDirectory("/storage/self/primary"))
        assertFalse(module.isValidGameDirectory("/storage/1234-5678"))
        assertFalse(module.isValidGameDirectory("/data/local/tmp/qlie"))
        assertFalse(module.isValidGameDirectory("C:\\Games\\SampleQlie"))
        assertFalse(module.isValidGameDirectory("content://example/tree/path"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/../qlie"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/./qlie"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/qlie\u0000"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/qlie\n"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/Android/data"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/android/DATA/com.tyranor.next.qlie/files"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/ANDROID/Obb/com.tyranor.next.qlie"))

        assertEquals("/", module.normalizeGameDirectory("///"))
        assertEquals("C:\\", module.normalizeGameDirectory("C:\\\\\\"))
        assertEquals("/storage/emulated/0/qlie ", module.normalizeGameDirectory("/storage/emulated/0/qlie ///"))
    }

    @Test
    fun rejectsInvalidAndOutsideStorageLaunchDirectories() {
        val regularFile = temporaryFolder.newFile("not_a_dir.pack")
        val nonStorageDir = temporaryFolder.newFolder("outside_storage_qlie")
        listOf(
            "",
            regularFile.path,
            nonStorageDir.path,
            temporaryFolder.root.resolve("does_not_exist").path,
            "/storage",
            "/storage/emulated/0",
            "/data/data/com.tyranor.next/files",
            "/storage/emulated/0/Android/data/foo",
        ).forEach { path ->
            assertEquals(
                path,
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                QlieExternalEngineModule.validateGameDirectoryForLaunch(path)?.error,
            )
        }
        // Valid canonical shared-storage directory passes launch gate.
        assertNull(
            QlieExternalEngineModule.validateGameDirectoryForLaunch(
                rawPath = "/storage/emulated/0/Games/SampleQlie/",
                resolveCanonical = { it },
                isDirectory = { true },
            ),
        )
        // Symlink resolving outside /storage/ is rejected after canonicalization.
        assertEquals(
            ExternalEngineErrorCode.INVALID_GAME_PATH,
            QlieExternalEngineModule.validateGameDirectoryForLaunch(
                rawPath = "/storage/emulated/0/Games/SymlinkOut",
                resolveCanonical = { "/data/data/com.tyranor.next/files" },
                isDirectory = { true },
            )?.error,
        )
    }

    @Test
    fun buildsLaunchIntentSpecWithExactProtocolExtrasAndSettingsJson() {
        val dir = temporaryFolder.newFolder("sample_qlie")

        val spec = QlieExternalEngineModule.buildLaunchIntentSpec(
            request = request(dir.path, title = "  Sample QLIE  "),
            locale = "zh-CN",
            resolved = QlieSettings(
                externalSaveRedirect = false,
                unlockGalleryLogs = true,
                pcSystemDataFile = "/storage/emulated/0/Saves/SystemData.dat",
                audio = false,
                floatingControls = false,
                fontFile = "/storage/emulated/0/Fonts/sample.ttf",
            ),
        )
        assertEquals("com.tyranor.next.qlie.action.RUN", spec.action)
        assertEquals("com.tyranor.next.qlie", spec.packageName)
        assertEquals("com.tyranor.next.qlie.QlieLaunchActivity", spec.launchActivity)
        assertEquals(
            setOf(
                "PROTOCOL_VERSION", "ENGINE", "GAME_ID", "GAME_NAME", "GAME_DIR", "SETTINGS_JSON", "LOCALE",
            ).map { "com.tyranor.next.extra.$it" }.toSet(),
            spec.extras.keys,
        )
        assertEquals(1, spec.extras["com.tyranor.next.extra.PROTOCOL_VERSION"])
        assertEquals("qlie", spec.extras["com.tyranor.next.extra.ENGINE"])
        assertEquals(dir.path, spec.extras["com.tyranor.next.extra.GAME_ID"])
        assertEquals("Sample QLIE", spec.extras["com.tyranor.next.extra.GAME_NAME"])
        assertEquals(dir.canonicalFile.path, spec.extras["com.tyranor.next.extra.GAME_DIR"])
        assertEquals("zh-CN", spec.extras["com.tyranor.next.extra.LOCALE"])

        val settingsJson = JSONObject(spec.extras.getValue("com.tyranor.next.extra.SETTINGS_JSON") as String)
        assertEquals(6, settingsJson.length())
        assertFalse(settingsJson.getBoolean("externalSaveRedirect"))
        assertTrue(settingsJson.getBoolean("unlockGalleryLogs"))
        assertEquals("/storage/emulated/0/Saves/SystemData.dat", settingsJson.getString("pcSystemDataFile"))
        assertFalse(settingsJson.getBoolean("audio"))
        assertFalse(settingsJson.getBoolean("floatingControls"))
        assertEquals("/storage/emulated/0/Fonts/sample.ttf", settingsJson.getString("fontFile"))

        // When unlockGalleryLogs is false, pcSystemDataFile must not be sent at launch.
        val disabledSpec = QlieExternalEngineModule.buildLaunchIntentSpec(
            request = request(dir.path, title = "Sample"),
            locale = "zh-CN",
            resolved = QlieSettings(
                unlockGalleryLogs = false,
                pcSystemDataFile = "/storage/emulated/0/Saves/SystemData.dat",
            ),
        )
        val disabledJson = JSONObject(disabledSpec.extras.getValue("com.tyranor.next.extra.SETTINGS_JSON") as String)
        assertFalse(disabledJson.getBoolean("unlockGalleryLogs"))
        assertEquals("", disabledJson.getString("pcSystemDataFile"))

        // Managed launch with exitToken + callbackPackage emits clean-exit callback extras.
        val callbackSpec = QlieExternalEngineModule.buildLaunchIntentSpec(
            request = request(dir.path, title = "Sample", exitToken = "550e8400-e29b-41d4-a716-446655440000"),
            locale = "zh-CN",
            resolved = QlieSettings(),
            callbackPackage = "com.tyranor.next",
        )
        assertEquals(
            "550e8400-e29b-41d4-a716-446655440000",
            callbackSpec.extras[QlieHostContract.EXTRA_EXIT_TOKEN],
        )
        assertEquals(
            "com.tyranor.next",
            callbackSpec.extras[QlieHostContract.EXTRA_EXIT_CALLBACK_PACKAGE],
        )

        // Blank exitToken or blank callbackPackage omits both callback extras.
        val noTokenSpec = QlieExternalEngineModule.buildLaunchIntentSpec(
            request = request(dir.path, title = "Sample", exitToken = "   "),
            locale = "zh-CN",
            resolved = QlieSettings(),
            callbackPackage = "com.tyranor.next",
        )
        assertFalse(noTokenSpec.extras.containsKey(QlieHostContract.EXTRA_EXIT_TOKEN))
        assertFalse(noTokenSpec.extras.containsKey(QlieHostContract.EXTRA_EXIT_CALLBACK_PACKAGE))

        assertTrue(QlieHostContract.isValidExitToken("550e8400-e29b-41d4-a716-446655440000"))
        assertFalse(QlieHostContract.isValidExitToken(""))
        assertFalse(QlieHostContract.isValidExitToken("token with space"))
        assertFalse(QlieHostContract.isValidExitToken("a".repeat(QlieHostContract.MAX_EXIT_TOKEN_LENGTH + 1)))

        // Long percent-encoded SAF URI (> 4096 chars) stays valid and preserves full GAME_ID + exit callback extras.
        val longSafUri = "content://com.android.externalstorage.documents/tree/primary%3AGames/document/" + "a".repeat(5_000)
        assertTrue(QlieHostContract.isValidGameId(longSafUri))
        val longUriSpec = QlieExternalEngineModule.buildLaunchIntentSpec(
            request = request(dir.path, title = "Sample", uri = longSafUri, exitToken = "550e8400-e29b-41d4-a716-446655440000"),
            locale = "zh-CN",
            resolved = QlieSettings(),
            callbackPackage = "com.tyranor.next",
        )
        assertEquals(longSafUri, longUriSpec.extras[QlieHostContract.EXTRA_GAME_ID])
        assertEquals("550e8400-e29b-41d4-a716-446655440000", longUriSpec.extras[QlieHostContract.EXTRA_EXIT_TOKEN])

        // Over-limit GAME_ID is never truncated, and omits callback extras so sender/receiver contracts stay aligned.
        val overLimitUri = "content://example/" + "a".repeat(QlieHostContract.MAX_GAME_ID_LENGTH)
        assertFalse(QlieHostContract.isValidGameId(overLimitUri))
        val overLimitSpec = QlieExternalEngineModule.buildLaunchIntentSpec(
            request = request(dir.path, title = "Sample", uri = overLimitUri, exitToken = "550e8400-e29b-41d4-a716-446655440000"),
            locale = "zh-CN",
            resolved = QlieSettings(),
            callbackPackage = "com.tyranor.next",
        )
        assertEquals(overLimitUri, overLimitSpec.extras[QlieHostContract.EXTRA_GAME_ID])
        assertFalse(overLimitSpec.extras.containsKey(QlieHostContract.EXTRA_EXIT_TOKEN))
        assertFalse(overLimitSpec.extras.containsKey(QlieHostContract.EXTRA_EXIT_CALLBACK_PACKAGE))
    }

    @Test
    fun trimsAndTruncatesGameNameAndFallsBackDefaults() {
        val dir = temporaryFolder.newFolder("titles")
        val spec = QlieExternalEngineModule.buildLaunchIntentSpec(
            request = request("${dir.path}/", "  ${"q".repeat(250)}  "),
            locale = "ja",
            resolved = QlieSettings(),
        )
        assertEquals("q".repeat(200), spec.extras["com.tyranor.next.extra.GAME_NAME"])
        assertEquals(dir.canonicalFile.path, spec.extras["com.tyranor.next.extra.GAME_DIR"])
        val json = JSONObject(spec.extras.getValue("com.tyranor.next.extra.SETTINGS_JSON") as String)
        assertEquals(6, json.length())
        assertTrue(json.getBoolean("externalSaveRedirect"))
        assertFalse(json.getBoolean("unlockGalleryLogs"))
        assertEquals("", json.getString("pcSystemDataFile"))
        assertTrue(json.getBoolean("audio"))
        assertTrue(json.getBoolean("floatingControls"))
        assertEquals("", json.getString("fontFile"))
    }

    @Test
    fun saveLocationFollowsExternalSaveRedirectAndPreservesExistingCaseVariant() {
        val root = temporaryFolder.newFolder("qlie_saves_default").canonicalFile
        val defaultLoc = GameSaveManager.qlieSaveLocation(root, externalSaveRedirect = true)
        assertTrue(defaultLoc.available)
        assertEquals(File(root, "SaveData"), defaultLoc.directory)
        assertEquals(R.string.save_location_engine_game_dir, defaultLoc.descriptionRes)
        assertFalse(defaultLoc.directory!!.exists())

        val rootCase = temporaryFolder.newFolder("qlie_saves_case").canonicalFile
        val lower = File(rootCase, "savedata").apply { mkdir() }
        val existingLoc = GameSaveManager.qlieSaveLocation(rootCase, externalSaveRedirect = true)
        assertTrue(existingLoc.available)
        assertEquals(lower.name, existingLoc.directory!!.name)

        val disabledLoc = GameSaveManager.qlieSaveLocation(root, externalSaveRedirect = false)
        assertFalse(disabledLoc.available)
        assertNull(disabledLoc.directory)
        assertEquals(R.string.save_location_engine_no_file_interface, disabledLoc.descriptionRes)

        val rootCollision = temporaryFolder.newFolder("qlie_saves_file_collision").canonicalFile
        File(rootCollision, "savedata").writeText("not-a-directory")
        val collisionLoc = GameSaveManager.qlieSaveLocation(rootCollision, externalSaveRedirect = true)
        assertFalse(collisionLoc.available)
        assertNull(collisionLoc.directory)
        assertEquals(R.string.save_location_engine_no_file_interface, collisionLoc.descriptionRes)

        val missingRoot = GameSaveManager.qlieSaveLocation(null, externalSaveRedirect = true)
        assertFalse(missingRoot.available)
        assertNull(missingRoot.directory)
        assertEquals(R.string.save_error_resolve_game_dir, missingRoot.descriptionRes)
    }

    @Test
    fun qlieSaveLocationPreservesPendingBackupCaseAndRecoversOnLaunch() {
        val root = temporaryFolder.newFolder("qlie_pending_case").canonicalFile
        val original = File(root, "savedata").apply { mkdir() }
        val backup = File(root, "savedata.import_backup")
        val staging = File(root, "savedata.import_staging").apply { mkdir() }
        File(original, "SystemData.dat").writeText("previous-qlie-save")

        val tx = com.tyranor.next.core.game.save.SaveImportTransaction(original, "qlie-game-uri")
        tx.prepare(staging)
        assertTrue(original.renameTo(backup))
        assertFalse(original.exists())

        val resolved = GameSaveManager.qlieSaveLocation(root, externalSaveRedirect = true, gameUri = "qlie-game-uri")
        assertTrue(resolved.available)
        val resolvedDir = requireNotNull(resolved.directory)
        assertEquals("savedata", resolvedDir.name)
        assertEquals(original, resolvedDir)

        com.tyranor.next.core.game.save.SaveImportTransaction(
            resolvedDir,
            "qlie-game-uri",
            physicalIdentity = true,
        ).restoreMissingForLaunch()
        assertEquals("previous-qlie-save", File(original, "SystemData.dat").readText())
        assertFalse(backup.exists())

        // Corrupt sidecar with backup blocks save resolution safely instead of silently switching to SaveData.
        val corruptRoot = temporaryFolder.newFolder("qlie_corrupt_tx").canonicalFile
        File(corruptRoot, "savedata.import_backup").mkdir()
        File(corruptRoot, "savedata.import_transaction").writeText("{corrupt")
        val blocked = GameSaveManager.qlieSaveLocation(corruptRoot, externalSaveRedirect = true, gameUri = "qlie-game-uri")
        assertFalse(blocked.available)
        assertNull(blocked.directory)
        assertEquals(R.string.save_error_save_dir_unavailable, blocked.descriptionRes)
        assertTrue(GameSaveManager.usesStrictSavePaths(EngineType.QLIE, strict = false))
    }

    @Test
    fun unwrapsOuterSaveDataFolderOnZipImport() {
        val staging = temporaryFolder.newFolder("extracted_qlie")
        val zipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zip ->
                zip.putNextEntry(ZipEntry("SaveData/"))
                zip.closeEntry()
                for (name in listOf("SystemData.dat", "SaveData001.dat")) {
                    zip.putNextEntry(ZipEntry("SaveData/$name"))
                    zip.write("qlie-$name".toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()

        assertEquals(2, GameSaveManager.extractZip(zipBytes.inputStream(), staging))
        val unwrapped = GameSaveManager.unwrapOuterDirs(staging, EngineType.QLIE)
        assertEquals("SaveData", unwrapped.name)
        assertTrue(File(unwrapped, "SystemData.dat").isFile)
        assertTrue(File(unwrapped, "SaveData001.dat").isFile)
    }

    @Test
    fun validateQliePermissionHintPathAcceptsSafeSharedStorageAndRejectsInvalidPaths() {
        assertEquals(
            "/storage/emulated/0/Games/QlieSample",
            com.tyranor.next.core.game.launch.EngineLauncher
                .validateQliePermissionHintPath("/storage/emulated/0/Games/QlieSample/"),
        )
        assertNull(
            com.tyranor.next.core.game.launch.EngineLauncher
                .validateQliePermissionHintPath(null),
        )
        assertNull(
            com.tyranor.next.core.game.launch.EngineLauncher
                .validateQliePermissionHintPath("relative/path"),
        )
        assertNull(
            com.tyranor.next.core.game.launch.EngineLauncher
                .validateQliePermissionHintPath("/storage/emulated/0/Android/data/com.example/game"),
        )
        assertNull(
            com.tyranor.next.core.game.launch.EngineLauncher
                .validateQliePermissionHintPath("/storage/emulated/0/Games/../Secret"),
        )
    }

    @Test
    fun qlieSaveDirectoryMatchesGameRootRejectsDriftedOrInvalidTargets() {
        val gameA = temporaryFolder.newFolder("qlie_game_a").canonicalFile
        val gameB = temporaryFolder.newFolder("qlie_game_b").canonicalFile
        val saveA = File(gameA, "SaveData")
        val lowerSaveA = File(gameA, "savedata")
        val nestedSaveA = File(saveA, "SaveData")
        val otherChildA = File(gameA, "OtherDir")

        assertTrue(
            com.tyranor.next.core.game.launch.EngineLauncher.qlieSaveDirectoryMatchesGameRoot(
                "save-directory:${saveA.path}",
                gameA.path,
            ),
        )
        assertTrue(
            com.tyranor.next.core.game.launch.EngineLauncher.qlieSaveDirectoryMatchesGameRoot(
                "save-directory:${lowerSaveA.path}",
                gameA.path,
            ),
        )
        assertFalse(
            com.tyranor.next.core.game.launch.EngineLauncher.qlieSaveDirectoryMatchesGameRoot(
                "save-directory:${saveA.path}",
                gameB.path,
            ),
        )
        assertFalse(
            com.tyranor.next.core.game.launch.EngineLauncher.qlieSaveDirectoryMatchesGameRoot(
                "save-directory:${nestedSaveA.path}",
                gameA.path,
            ),
        )
        assertFalse(
            com.tyranor.next.core.game.launch.EngineLauncher.qlieSaveDirectoryMatchesGameRoot(
                "save-directory:${otherChildA.path}",
                gameA.path,
            ),
        )
        assertFalse(
            com.tyranor.next.core.game.launch.EngineLauncher.qlieSaveDirectoryMatchesGameRoot(
                saveA.path,
                gameA.path,
            ),
        )
        val symlinkGameA = File(temporaryFolder.root.canonicalFile, "qlie_game_a_symlink")
        java.nio.file.Files.createSymbolicLink(symlinkGameA.toPath(), gameB.toPath())
        assertFalse(
            com.tyranor.next.core.game.launch.EngineLauncher.qlieSaveDirectoryMatchesGameRoot(
                "save-directory:${File(symlinkGameA, "SaveData").path}",
                symlinkGameA.path,
            ),
        )
        val gameWithSymlinkSave = temporaryFolder.newFolder("qlie_game_symlink_save").canonicalFile
        val saveB = File(gameB, "SaveData").apply { mkdirs() }
        val symlinkSave = File(gameWithSymlinkSave, "SaveData")
        java.nio.file.Files.createSymbolicLink(symlinkSave.toPath(), saveB.toPath())
        assertFalse(
            com.tyranor.next.core.game.launch.EngineLauncher.qlieSaveDirectoryMatchesGameRoot(
                "save-directory:${symlinkSave.path}",
                gameWithSymlinkSave.path,
            ),
        )
    }

    private fun request(
        path: String,
        title: String = "",
        uri: String = path,
        exitToken: String? = null,
    ) = ExternalEngineLaunchRequest(
        game = ScanGame(
            title = title,
            uri = uri,
            engine = EngineType.QLIE,
            launchTarget = EngineScanner.LAUNCH_TARGET_GAME_DIR,
            externalModuleAlias = QlieExternalEngineModule.defaultAlias,
        ),
        gameDirectoryPath = path,
        exitToken = exitToken,
    )
}
