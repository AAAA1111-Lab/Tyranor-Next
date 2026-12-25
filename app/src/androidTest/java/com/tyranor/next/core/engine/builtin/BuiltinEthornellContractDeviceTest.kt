package com.tyranor.next.core.engine.builtin

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.LaunchContract
import com.core.ethornell.EthornellActivity
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.EthornellPrepareError
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.EthornellPaths
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.settings.EngineSettingsResolver
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real Ethornell launch Intent and preparation without starting a host. */
@RunWith(AndroidJUnit4::class)
class BuiltinEthornellContractDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "builtin-ethornell-${UUID.randomUUID()}")

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun ethornellPlanUsesEthornellActivityWithRequiredRuntimePackAndIsMigrated() {
        val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.ETHORNELL))
        assertEquals(EthornellActivity::class.java, plan.activity)
        assertEquals(NativeRuntimePack.PACK_ETHORNELL, plan.pack)
        assertFalse(plan.optionalPack)
        assertNull(plan.discriminator)
        assertTrue(EngineType.ETHORNELL in BuiltinEngineRegistry.migrated)
        assertEquals(19, BuiltinEngineRegistry.migrated.size)
        assertEquals(
            BuiltinEngineRegistry.Identity(BuiltinEngineRegistry.Role.GAME, EngineType.ETHORNELL),
            BuiltinEngineRegistry.identify(EthornellActivity::class.java),
        )

        val game = game(EngineType.ETHORNELL)
        val settings = resolveSettings(game, root.path)
        assertEquals(
            listOf(BuiltinRuntimePack(NativeRuntimePack.PACK_ETHORNELL, optional = false)),
            BuiltinEngineRegistry.runtimePacks(EngineType.ETHORNELL, settings),
        )
    }

    @Test
    fun ethornellIntentWritesOnlyLegacyExtrasWithCanonicalPathAliases() {
        val gameDir = dir("ethornell-intent")
        val aliasDir = dir("intent-alias")
        val aliasPath = "${aliasDir.absolutePath}/../${gameDir.name}/"
        val game = fileGame(gameDir)
        val base = resolveSettings(game, gameDir.absolutePath)
        val intent = BuiltinEngineRegistry.migrated.getValue(EngineType.ETHORNELL)
            .buildIntent(
                app,
                aliasPath,
                game,
                base.copy(ethornellNls = "gbk", ethornellTextHidpi = true, ethornellFont = ""),
            )

        val component = ComponentName(app, EthornellActivity::class.java)
        assertEquals(component, intent.component)
        val info = requireNotNull(intent.resolveActivityInfo(app.packageManager, 0))
        assertEquals(component.className, info.name)
        assertEquals(app.packageName + ":ethornell", info.processName)
        assertFalse(info.exported)

        val canonical = gameDir.canonicalPath
        assertEquals(canonical, intent.getStringExtra(LaunchContract.PATH))
        assertEquals(canonical, intent.getStringExtra(LaunchContract.GAME_PATH))
        assertFalse(intent.hasExtra(LaunchContract.PROJECT_ROOT))
        assertFalse(intent.hasExtra(LaunchContract.GAME_DIR))
        assertFalse(intent.hasExtra(LaunchContract.LAUNCH_TARGET))
        assertEquals(game.uri, intent.getStringExtra(LaunchContract.ROOT_URI))
        assertEquals(LaunchContract.LAUNCH_MODE_ETHORNELL, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
        assertEquals("gbk", intent.getStringExtra(LaunchContract.ETHORNELL_NLS))
        assertTrue(intent.hasExtra(LaunchContract.ETHORNELL_TEXT_HIDPI))
        assertTrue(intent.getBooleanExtra(LaunchContract.ETHORNELL_TEXT_HIDPI, false))
        assertEquals("", intent.getStringExtra(LaunchContract.ETHORNELL_FONT_PATH))
        assertTrue(intent.hasExtra(LaunchContract.ETHORNELL_FONT_PATH))
        assertEquals(
            File(gameDir.canonicalFile, "savedata").absolutePath,
            intent.getStringExtra(LaunchContract.ETHORNELL_USER_DATA_DIR),
        )
        assertEquals(
            AppLocaleController.wrap(app).resources.configuration.locales[0].toLanguageTag(),
            intent.getStringExtra(LaunchContract.UI_LANGUAGE_TAG),
        )
        assertEquals(
            setOf(
                LaunchContract.PATH,
                LaunchContract.GAME_PATH,
                LaunchContract.ROOT_URI,
                LaunchContract.LAUNCH_MODE,
                LaunchContract.ETHORNELL_NLS,
                LaunchContract.ETHORNELL_TEXT_HIDPI,
                LaunchContract.ETHORNELL_FONT_PATH,
                LaunchContract.ETHORNELL_USER_DATA_DIR,
                LaunchContract.UI_LANGUAGE_TAG,
            ),
            intent.extras?.keySet().orEmpty(),
        )
        assertFalse(intent.hasExtra(LaunchContract.ETHORNELL_DISPATCH_TOKEN))
        assertFalse(intent.hasExtra(LaunchContract.CMVS_LAUNCH_TOKEN))
    }

    @Test
    fun ethornellIntentPreservesNlsHidpiAndValidatedFontValues() {
        val gameDir = dir("ethornell-options")
        val game = fileGame(gameDir)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ETHORNELL)
        val base = resolveSettings(game, gameDir.absolutePath)

        for (nls in listOf("", "auto", "utf8", "gbk", "big5", "sjis", "日本語")) {
            val intent = adapter.buildIntent(app, gameDir.absolutePath, game, base.copy(ethornellNls = nls))
            assertTrue("nls key must stay present for [$nls]", intent.hasExtra(LaunchContract.ETHORNELL_NLS))
            assertEquals(nls, intent.getStringExtra(LaunchContract.ETHORNELL_NLS))
        }
        val hidpiTrue = adapter.buildIntent(app, gameDir.absolutePath, game, base.copy(ethornellTextHidpi = true))
        assertTrue(hidpiTrue.hasExtra(LaunchContract.ETHORNELL_TEXT_HIDPI))
        assertTrue(hidpiTrue.getBooleanExtra(LaunchContract.ETHORNELL_TEXT_HIDPI, false))
        val hidpiFalse = adapter.buildIntent(app, gameDir.absolutePath, game, base.copy(ethornellTextHidpi = false))
        assertTrue(hidpiFalse.hasExtra(LaunchContract.ETHORNELL_TEXT_HIDPI))
        assertFalse(hidpiFalse.getBooleanExtra(LaunchContract.ETHORNELL_TEXT_HIDPI, true))

        val filesDir = canonicalDir("ethornell-font-files")
        val context = isolatedContext(filesDir)
        val fontsDir = File(filesDir, "fonts").apply { check(mkdirs() || isDirectory) }
        val font = File(fontsDir, "fixture.ttf").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        try {
            val valid = adapter.buildIntent(
                context,
                gameDir.absolutePath,
                game,
                base.copy(ethornellFont = font.absolutePath),
            )
            assertEquals(
                EthornellPaths.validatedFont(filesDir, font.absolutePath),
                valid.getStringExtra(LaunchContract.ETHORNELL_FONT_PATH),
            )
            assertEquals(font.canonicalPath, valid.getStringExtra(LaunchContract.ETHORNELL_FONT_PATH))

            val empty = adapter.buildIntent(context, gameDir.absolutePath, game, base.copy(ethornellFont = ""))
            assertTrue(empty.hasExtra(LaunchContract.ETHORNELL_FONT_PATH))
            assertEquals("", empty.getStringExtra(LaunchContract.ETHORNELL_FONT_PATH))

            val wrongExtension = File(fontsDir, "fixture.txt").apply { writeText("not a font") }
            val outside = File(filesDir, "outside.ttf").apply { writeText("outside") }
            for (fontPath in listOf(
                wrongExtension.absolutePath,
                File(fontsDir, "missing.ttf").absolutePath,
                outside.absolutePath,
            )) {
                val invalid = adapter.buildIntent(
                    context,
                    gameDir.absolutePath,
                    game,
                    base.copy(ethornellFont = fontPath),
                )
                assertTrue("font key must stay present for [$fontPath]", invalid.hasExtra(LaunchContract.ETHORNELL_FONT_PATH))
                assertNull(invalid.getStringExtra(LaunchContract.ETHORNELL_FONT_PATH))
            }
        } finally {
            font.delete()
            fontsDir.deleteRecursively()
        }
    }

    @Test
    fun ethornellPrepareLaunchRejectsInvalidResourceRootAndBootstrapWithoutToken() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ETHORNELL)
        val filesDir = canonicalDir("ethornell-prepare-files")
        val context = isolatedContext(filesDir)
        val settings = resolveSettings(game(EngineType.ETHORNELL), root.path)

        val emptyDir = dir("ethornell-empty")
        val bootstrap = adapter.prepareLaunch(context, fileGame(emptyDir), emptyDir.absolutePath, settings)
        assertEquals(LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.BOOTSTRAP), bootstrap.failure)
        assertNull(bootstrap.dispatchToken)
        assertFalse(File(emptyDir, "savedata").exists())

        val missing = File(root, "ethornell-missing-${UUID.randomUUID()}")
        val missingResult = adapter.prepareLaunch(context, fileGame(missing), missing.absolutePath, settings)
        assertEquals(
            LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.RESOURCE_ROOT),
            missingResult.failure,
        )
        assertNull(missingResult.dispatchToken)

        val regularFile = File(root, "ethornell-file-${UUID.randomUUID()}").apply { writeText("not a directory") }
        val fileResult = adapter.prepareLaunch(context, fileGame(regularFile), regularFile.absolutePath, settings)
        assertEquals(
            LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.RESOURCE_ROOT),
            fileResult.failure,
        )
        assertNull(fileResult.dispatchToken)

        val validFixture = ethornellFixture("ethornell-content-outside")
        val contentGame = ScanGame(
            title = "Fixture",
            uri = "content://builtin-fixture/ETHORNELL/${UUID.randomUUID()}",
            engine = EngineType.ETHORNELL,
            launchTarget = "fixture-target",
        )
        val outsideStorage = adapter.prepareLaunch(context, contentGame, validFixture.absolutePath, settings)
        assertEquals(
            LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.RESOURCE_ROOT),
            outsideStorage.failure,
        )
        assertNull(outsideStorage.dispatchToken)
        assertFalse(File(validFixture, "savedata").exists())

        val unreadable = dir("ethornell-unreadable")
        val unreadableGame = fileGame(unreadable)
        try {
            assertTrue(unreadable.setReadable(false, false))
            assertFalse(unreadable.canRead())
            val result = adapter.prepareLaunch(context, unreadableGame, unreadable.absolutePath, settings)
            assertEquals(
                LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.RESOURCE_ROOT),
                result.failure,
            )
            assertNull(result.dispatchToken)
        } finally {
            unreadable.setReadable(true, true)
        }

        assertEquals("/storage/emulated/0", ethornellStorageRoot("/storage/emulated/0/Games/Fixture")?.path)
        assertEquals("/storage/ABCD-1234", ethornellStorageRoot("/storage/ABCD-1234/Games/Fixture")?.path)
        assertNull(ethornellStorageRoot("/data/user/0/fixture"))
    }

    @Test
    fun ethornellPrepareLaunchValidatesFontAndCreatesGameLocalUserData() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ETHORNELL)
        val filesDir = canonicalDir("ethornell-userdata-files")
        val context = isolatedContext(filesDir)
        val fontsDir = File(filesDir, "fonts").apply { check(mkdirs() || isDirectory) }
        val font = File(fontsDir, "fixture.ttf").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        try {
            val fontFixture = ethornellFixture("ethornell-font-stage")
            val fontGame = fileGame(fontFixture)
            val base = resolveSettings(fontGame, fontFixture.absolutePath)
            val missingFont = adapter.prepareLaunch(
                context,
                fontGame,
                fontFixture.absolutePath,
                base.copy(ethornellFont = File(fontsDir, "missing.ttf").absolutePath),
            )
            assertEquals(LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.FONT), missingFont.failure)
            assertNull(missingFont.dispatchToken)
            assertFalse(File(fontFixture, "savedata").exists())

            val successFixture = ethornellFixture("ethornell-valid")
            val successGame = fileGame(successFixture)
            val success = adapter.prepareLaunch(
                context,
                successGame,
                successFixture.absolutePath,
                resolveSettings(successGame, successFixture.absolutePath).copy(ethornellFont = font.absolutePath),
            )
            assertNull(success.failure)
            assertNull(success.dispatchToken)
            assertTrue(File(successFixture, "savedata").isDirectory)

            val emptyFontFixture = ethornellFixture("ethornell-empty-font")
            val emptyFontGame = fileGame(emptyFontFixture)
            val emptyFont = adapter.prepareLaunch(
                context,
                emptyFontGame,
                emptyFontFixture.absolutePath,
                resolveSettings(emptyFontGame, emptyFontFixture.absolutePath).copy(ethornellFont = ""),
            )
            assertNull(emptyFont.failure)
            assertNull(emptyFont.dispatchToken)
            assertTrue(File(emptyFontFixture, "savedata").isDirectory)

            val blockedFixture = ethornellFixture("ethornell-blocked-savedata")
            File(blockedFixture, "savedata").writeText("not a directory")
            val blockedGame = fileGame(blockedFixture)
            val blocked = adapter.prepareLaunch(
                context,
                blockedGame,
                blockedFixture.absolutePath,
                resolveSettings(blockedGame, blockedFixture.absolutePath).copy(ethornellFont = ""),
            )
            assertEquals(LaunchResult.Failure.EthornellPrepareFailed(EthornellPrepareError.USER_DATA), blocked.failure)
            assertNull(blocked.dispatchToken)
        } finally {
            font.delete()
            fontsDir.deleteRecursively()
        }
    }

    private fun isolatedContext(filesDir: File): Context = object : ContextWrapper(app) {
        override fun getFilesDir(): File = filesDir
    }

    private fun ethornellFixture(name: String): File = dir(name).apply {
        File(this, "system.arc").writeBytes(ethornellArchive())
    }

    /** Minimal single-entry PackFile header with a non-empty `ipl._bp` bootstrap entry. */
    private fun ethornellArchive(): ByteArray = ByteArray(16 + 32 + 4).apply {
        "PackFile    ".toByteArray(Charsets.US_ASCII).copyInto(this)
        this[12] = 1
        "ipl._bp".toByteArray(Charsets.US_ASCII).copyInto(this, 16)
        this[16 + 16 + 4] = 4
    }

    private fun dir(name: String): File = File(root, "$name-${UUID.randomUUID()}").apply {
        check(mkdirs() || isDirectory) { "fixture directory was not created" }
    }

    private fun canonicalDir(name: String): File = dir(name).canonicalFile

    private fun fileGame(gameDir: File) = ScanGame(
        title = "Fixture",
        uri = Uri.fromFile(gameDir).toString(),
        engine = EngineType.ETHORNELL,
        launchTarget = "fixture-target",
    )

    private fun game(engine: EngineType) = ScanGame(
        title = "Fixture",
        uri = "content://builtin-fixture/${engine.name}/${UUID.randomUUID()}",
        engine = engine,
        launchTarget = "fixture-target",
    )

    private fun resolveSettings(game: ScanGame, path: String) =
        EngineSettingsResolver.resolve(app, game, path)
}
