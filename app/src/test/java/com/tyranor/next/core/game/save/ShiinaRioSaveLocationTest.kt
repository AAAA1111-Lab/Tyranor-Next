package com.tyranor.next.core.game.save

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.save.sync.SaveContentHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipOutputStream

class ShiinaRioSaveLocationTest {
    @get:Rule
    val temp = TemporaryFolder(File(System.getProperty("java.io.tmpdir")!!).canonicalFile)

    private val exclude = GameSaveManager.Companion::isShiinaRioHostEntry
    private fun location(game: File?) =
        GameSaveManager.shiinaRioSaveLocation(game) { SavePathSafety.requireSafeRoot(it) }

    private fun File.write(relative: String, content: String = relative) = resolve(relative).apply {
        parentFile!!.mkdirs()
        writeText(content)
    }

    @Test
    fun resolvesWithoutCreatingTheHostTreeAndRejectsUnsafeAncestors() {
        val game = temp.newFolder("作品")
        assertEquals(game.resolve(".tyranor/openshiina/scn"), location(game).directory)
        assertFalse(game.resolve(".tyranor").exists())
        assertNull(location(null).directory)
        assertNull(location(temp.newFolder("space ")).directory)
        for (path in listOf(".tyranor", ".tyranor/openshiina", ".tyranor/openshiina/scn")) {
            val occupied = game.write(path)
            assertNull(location(game).directory)
            Files.delete(occupied.toPath())
            Files.createSymbolicLink(occupied.toPath(), temp.newFolder().toPath())
            assertNull(location(game).directory)
            Files.delete(occupied.toPath())
        }
    }

    @Test
    fun followsTheMigrationMarkerInsteadOfTheDirectory() {
        val game = temp.newFolder()
        val legacy = game.resolve(".tyranor/openshiina/scn")
        assertEquals(legacy, location(game).directory)
        game.write("SaveData/ShiinaRio/scn/作品/slot.dat")
        assertEquals(legacy, location(game).directory)
        val marker = game.write("SaveData/ShiinaRio/.migrated-savedata-v1", "")
        assertEquals(game.resolve("SaveData/ShiinaRio/scn"), location(game).directory)
        assertFalse(legacy.exists())
        Files.delete(marker.toPath())
        Files.createDirectory(marker.toPath())
        assertNull(location(game).directory)

        val lowercase = temp.newFolder()
        lowercase.write("savedata/shiinario/.migrated-savedata-v1", "")
        assertEquals(lowercase.resolve("savedata/shiinario/scn"), location(lowercase).directory)
    }

    @Test
    fun resolvesTheNewLocationWithoutCreatingIt() {
        val game = temp.newFolder()
        game.write("savedata/ShiinaRio/.migrated-savedata-v1", "")
        val scn = game.resolve("savedata/ShiinaRio/scn")
        assertEquals(scn, location(game).directory)
        assertFalse(scn.exists())
    }

    @Test
    fun rejectsLinkedNewLocations() {
        for (linked in listOf("savedata", "savedata/ShiinaRio", "savedata/ShiinaRio/scn")) {
            val game = temp.newFolder()
            val outside = temp.newFolder()
            outside.write("ShiinaRio/.migrated-savedata-v1", "")
            outside.write(".migrated-savedata-v1", "")
            val link = game.resolve(linked)
            link.parentFile!!.mkdirs()
            if (linked.endsWith("scn")) game.write("savedata/ShiinaRio/.migrated-savedata-v1", "")
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            assertNull(linked, location(game).directory)
        }
    }

    @Test
    fun restoringLegacyZipLeavesMarkerAndOriginalSavesAlone() {
        val game = temp.newFolder()
        val untouched = listOf(
            game.write("savedata/ShiinaRio/.migrated-savedata-v1", "1"),
            game.write("savedata/PC.sav"), game.write("savedata/scn/PC.sav"), game.write("savedata/MAGES/sg-pc/SYSTEM"),
        )
        val before = untouched.associateWith { it.readText() }
        val scn = location(game).directory!!
        scn.write("作品/old.dat")
        val extracted = temp.newFolder()
        extracted.write("作品/slot.dat", "restored")
        val restore = { previous: File, target: File ->
            GameSaveManager.restoreExcludedContents(previous, target, exclude, rejectExisting = true)
        }
        assertEquals(1, GameSaveManager.importSaveDirectory(scn, exclude, restore) {
            GameSaveManager.unwrapOuterDirs(extracted, EngineType.SHIINARIO)
        })
        assertEquals("restored", scn.resolve("作品/slot.dat").readText())
        assertFalse(scn.resolve("作品/old.dat").exists())
        assertEquals(1, GameSaveManager.deleteSaveDirectory(scn, exclude, restore))
        before.forEach { (file, content) -> assertEquals(content, file.readText()) }
        assertEquals(game.resolve("savedata/ShiinaRio/scn"), location(game).directory)
    }

    @Test
    fun zipAndVersionsPreserveSchemeNamesAndExcludeLocalData() {
        val game = temp.newFolder()
        val scn = location(game).directory!!
        val host = scn.parentFile!!
        val local = listOf(
            game.write("RIO.INI"), game.write("data.war"), host.write("settings.json"),
            host.write("engine/Formats.Json"), host.write(".migrated-scn-v1-abcdef"),
            scn.write("作品 A/engine.log"), scn.write("作品 A/perf.log"), scn.write("作品 A/crash.log"),
            scn.write("作品 A/.migrate-123.tmp"),
        )
        val localContents = local.associateWith { it.readText() }
        val saves = listOf("作品 A/slot.dat", "作品 A/system.dat", "B/slot.dat")
        saves.forEach { scn.write(it) }
        val files = mutableListOf<File>()
        GameSaveManager.collectFiles(scn, files, exclude, strict = true)
        assertEquals(saves.toSet(), files.map { it.relativeTo(scn).invariantSeparatorsPath }.toSet())
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use {
            assertEquals(saves.size, GameSaveManager.writeZipContents(scn, scn, it, mutableSetOf(), exclude, strict = true))
        }
        assertEquals(SaveContentHash.files(scn, files), SaveContentHash.archive(zip))
        val extracted = temp.newFolder()
        zip.inputStream().use { GameSaveManager.extractZip(it, extracted) }
        extracted.write("作品 A/engine.log", "foreign")
        scn.write("作品 A/slot.dat", "changed")
        val stale = scn.write("B/stale.dat")
        val restore = { previous: File, target: File ->
            GameSaveManager.restoreExcludedContents(previous, target, exclude, rejectExisting = true)
        }
        assertEquals(saves.size, GameSaveManager.importSaveDirectory(scn, exclude, restore) {
            GameSaveManager.unwrapOuterDirs(extracted, EngineType.SHIINARIO)
        })
        saves.forEach { assertEquals(it, scn.resolve(it).readText()) }
        assertFalse(stale.exists())
        assertEquals(saves.size, GameSaveManager.deleteSaveDirectory(scn, exclude, restore))
        saves.forEach { assertFalse(scn.resolve(it).exists()) }
        localContents.forEach { (file, content) -> assertEquals(content, file.readText()) }
    }

    @Test
    fun unwrapsScnOnlyAndRejectsFlatSlotsBeforeReplacingSaves() {
        val extracted = temp.newFolder()
        val wrapped = extracted.resolve("scn")
        wrapped.write("作品/slot.dat")
        assertEquals(wrapped, GameSaveManager.unwrapOuterDirs(extracted, EngineType.SHIINARIO))
        assertEquals(wrapped, GameSaveManager.unwrapOuterDirs(wrapped, EngineType.SHIINARIO))
        val scn = location(temp.newFolder()).directory!!
        val old = scn.write("作品/slot.dat", "old")
        for (path in listOf("slot.dat", "scn/slot.dat", "scn/scn/作品/slot.dat", ".tyranor/openshiina/scn/作品/slot.dat",
            "savedata/PC.sav", "savedata/ShiinaRio/scn/作品/slot.dat", "ShiinaRio/scn/作品/slot.dat",
            "MAGES/sg-pc/SYSTEM.DAT", "Minori/eden0001.sav")) {
            val invalid = temp.newFolder()
            invalid.write(path)
            val error = assertThrows(GameSaveException::class.java) {
                GameSaveManager.importSaveDirectory(scn, exclude) {
                    GameSaveManager.unwrapOuterDirs(invalid, EngineType.SHIINARIO)
                }
            }
            val foreign = listOf("savedata", "ShiinaRio", "MAGES", "Minori").any { path.startsWith("$it/") }
            assertEquals(path, if (foreign) SaveErrorCode.FOREIGN_SAVE_ARCHIVE else SaveErrorCode.NO_FILES_IN_ZIP, error.code)
            assertEquals("old", old.readText())
        }
    }
}
