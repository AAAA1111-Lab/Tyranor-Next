package com.tyranor.next.core.game.save

import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** MAGES. 与 Minori：存档目录由宿主建立并迁移，主 App 在此之前不能写入。 */
class HostCreatedSaveLocationTest {
    @get:Rule
    val temp = TemporaryFolder(File(System.getProperty("java.io.tmpdir")!!).canonicalFile)

    private fun mages(game: File?, profile: String = "sg-pc") =
        GameSaveManager.impactoSaveLocation(game, profile, "game") { SavePathSafety.requireSafeRoot(it) }

    private fun minori(game: File?) =
        GameSaveManager.minoriSaveLocation(game, "game") { SavePathSafety.requireSafeRoot(it) }

    private fun File.write(relative: String, content: String = relative) = resolve(relative).apply {
        parentFile!!.mkdirs()
        writeText(content)
    }

    @Test
    fun waitsForTheHostToCreateTheDirectory() {
        for ((path, locate) in listOf("savedata/MAGES/sg-pc" to { it: File -> mages(it) }, "savedata/Minori" to { it: File -> minori(it) })) {
            val game = temp.newFolder()
            game.write("savedata/PC.sav")
            val pending = locate(game)
            // 路径仍用作启动前后一致的标识。
            assertEquals(game.resolve(path), pending.directory)
            assertFalse(pending.available)
            assertEquals(R.string.save_location_host_not_ready, pending.descriptionRes)
            assertFalse(game.resolve(path).exists())

            assertTrue(game.resolve(path).mkdirs())
            assertTrue(locate(game).available)
            assertEquals(pending.directory, locate(game).directory)
        }
        assertNull(mages(null).directory)
        assertNull(minori(null).directory)
    }

    @Test
    fun unfinishedMigrationIsNotManageable() {
        val game = temp.newFolder()
        val magesTemp = game.write("savedata/MAGES/sg-pc/.tyn-migrate-SYSTEM.tmp")
        val minoriTemp = game.write("savedata/Minori/.save.dat.tyn-migrate.tmp")
        assertFalse(mages(game).available)
        assertFalse(minori(game).available)
        assertTrue(magesTemp.delete())
        assertTrue(minoriTemp.delete())
        // 宿主探测可写性时被杀留下的文件不会再被清理，不能因此一直不可用。
        game.write("savedata/MAGES/sg-pc/.tyn-migrate-123456.tmp")
        assertTrue(mages(game).available)
        assertTrue(minori(game).available)
    }

    @Test
    fun interruptedImportStaysRecoverable() {
        val game = temp.newFolder()
        val directory = game.resolve("savedata/MAGES/sg-pc")
        val backup = game.resolve("savedata/MAGES/sg-pc.import_backup")
        backup.write("SYSTEM", "old")
        val transaction = SaveImportTransaction(directory, "game", physicalIdentity = true)
        assertFalse(mages(game).available)
        transaction.prepare(temp.newFolder())
        assertTrue(mages(game).available)
        transaction.restoreMissingForLaunch()
        assertEquals("old", directory.resolve("SYSTEM").readText())
    }

    @Test
    fun usesTheLibraryProfileAndRejectsUnsafeNames() {
        val game = temp.newFolder()
        game.write("savedata/MAGES/mo6tw/SYSTEM")
        assertTrue(mages(game, "mo6tw").available)
        assertFalse(mages(game, "mo6tw-pc").available)
        for (profile in listOf("", "..", "a/b", "a\\b", ".hidden")) assertNull(profile, mages(game, profile).directory)
    }

    @Test
    fun minoriReusesExistingSpellings() {
        val game = temp.newFolder()
        game.write("SaveData/MINORI/save.dat")
        assertEquals(game.resolve("SaveData/MINORI"), minori(game).directory)
        assertTrue(minori(game).available)
    }

    @Test
    fun rejectsLinkedDirectories() {
        for (linked in listOf("savedata", "savedata/Minori")) {
            val game = temp.newFolder()
            val link = game.resolve(linked)
            link.parentFile!!.mkdirs()
            Files.createSymbolicLink(link.toPath(), temp.newFolder().apply { resolve("Minori").mkdir() }.toPath())
            assertNull(linked, minori(game).directory)
        }
    }

    @Test
    fun importAndClearOnlyTouchTheOwnDirectory() {
        val cases = listOf(
            Triple(EngineType.IMPACTO, "savedata/MAGES/sg-pc", GameSaveManager.Companion::isImpactoHostEntry),
            Triple(EngineType.MINORI, "savedata/Minori", GameSaveManager.Companion::isMinoriHostEntry),
        )
        for ((engine, path, exclude) in cases) {
            val game = temp.newFolder()
            val directory = game.resolve(path)
            val kept = listOf(
                game.write("savedata/PC.sav"), game.write("savedata/Other/slot.dat"),
                game.write("savedata/MAGES/chlcc/SYSTEM"),
                if (engine == EngineType.MINORI) directory.write("backup/1-save.dat") else directory.write("SYSTEM.private-0a1b2c3d"),
            )
            val before = kept.associateWith { it.readText() }
            directory.write("SYSTEM", "old")
            directory.write("stale.dat")
            val files = mutableListOf<File>()
            GameSaveManager.collectFiles(directory, files, exclude, strict = true)
            assertEquals(setOf("SYSTEM", "stale.dat"), files.map { it.name }.toSet())

            val extracted = temp.newFolder()
            extracted.write("$path/SYSTEM", "restored")
            val restore = { previous: File, target: File ->
                GameSaveManager.restoreExcludedContents(previous, target, exclude, rejectExisting = true)
            }
            assertEquals(1, GameSaveManager.importSaveDirectory(directory, exclude, restore) {
                GameSaveManager.unwrapOuterDirs(extracted, engine, "sg-pc")
            })
            assertEquals("restored", directory.resolve("SYSTEM").readText())
            assertFalse(directory.resolve("stale.dat").exists())
            assertEquals(1, GameSaveManager.deleteSaveDirectory(directory, exclude, restore))
            assertFalse(directory.resolve("SYSTEM").exists())
            // 清空后目录仍在，可以继续导入或恢复历史版本。
            assertTrue(directory.isDirectory)
            before.forEach { (file, content) -> assertEquals(content, file.readText()) }
        }
    }

    @Test
    fun rejectsArchivesWithForeignOrMissingSaves() {
        val invalid = listOf(
            EngineType.IMPACTO to listOf("savedata/PC.sav", "savedata/MAGES/sg-pc/SYSTEM"),
            EngineType.IMPACTO to listOf("MAGES/chlcc/SYSTEM"),
            EngineType.IMPACTO to listOf("sg-pc/SYSTEM", "chlcc/SYSTEM"),
            EngineType.IMPACTO to listOf("SYSTEM.private-0a1b2c3d"),
            EngineType.MINORI to listOf("savedata/PC.sav", "savedata/Minori/save.dat"),
            EngineType.MINORI to listOf("Other/save.dat"),
            EngineType.MINORI to listOf("backup/save.dat"),
        )
        for ((engine, paths) in invalid) {
            val extracted = temp.newFolder()
            paths.forEach { extracted.write(it) }
            val error = assertThrows(paths.toString(), GameSaveException::class.java) {
                GameSaveManager.unwrapOuterDirs(extracted, engine, "sg-pc")
            }
            assertEquals(SaveErrorCode.NO_FILES_IN_ZIP, error.code)
        }
        val nested = temp.newFolder()
        nested.write("jpn/SYSTEM.DAT")
        assertEquals(nested, GameSaveManager.unwrapOuterDirs(nested, EngineType.IMPACTO, "rne"))
    }
}
