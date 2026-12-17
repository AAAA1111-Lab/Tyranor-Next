package com.tyranor.next.core.game.save

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.save.sync.SaveContentHash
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
import java.util.zip.ZipOutputStream

class AgeSaveLocationTest {
    @get:Rule
    val temp = TemporaryFolder(File(System.getProperty("java.io.tmpdir")!!).canonicalFile)

    private val exclude: (String) -> Boolean = GameSaveManager.Companion::isAgeHostEntry

    private fun location(game: File?) = GameSaveManager.ageSaveLocation(game) { SavePathSafety.requireSafeRoot(it) }

    @Test
    fun resolvesGameLocalDataWithoutPreemptingHostMigration() {
        val game = temp.newFolder("創刻")
        val data = game.resolve("ome-data")
        assertEquals(data, location(game).directory)
        assertTrue(location(game).available)
        assertFalse(data.exists())
        assertNull(location(null).directory)
        assertNull(location(temp.newFolder("space ")).directory)
        data.writeText("occupied")
        assertFalse(location(game).available)
        assertTrue(data.delete())
        Files.createSymbolicLink(data.toPath(), temp.newFolder().toPath())
        assertNull(location(game).directory)
    }

    @Test
    fun zipAndSyncUseSameRelativeSavesAndRestoreKeepsLocalHostFiles() {
        val game = temp.newFolder()
        val data = location(game).directory!!
        val resource = game.resolve("SYS4INI.BIN").apply { writeText("game") }
        val local = listOf(
            "tyn-launch.json", "run.lock", "diagnostics/log.txt", "mods/test/script.lua",
            "android-overlay.json", "profile.toml", "SYS4REG.INI", "SYS4REG.INI.\$tmp",
        )
        val saves = listOf(
            "SAVE/SAVE.DAT", "SAVE/SAVE00.DAT", "SAVE/SAVE00.STH", "SAVE/RT.BAK",
            "SAVE/SAVE00.modstate.json", "SAVE/.ome-recovery/versions/1/manifest.txt",
            "SAVE/.ome-recovery/versions/1/SAVE00.DAT",
        )
        for (name in local + saves) data.resolve(name).apply { parentFile!!.mkdirs(); writeText(name) }
        val files = mutableListOf<File>()
        GameSaveManager.collectFiles(data, files, exclude, strict = true)
        assertEquals(saves.toSet(), files.map { it.relativeTo(data).invariantSeparatorsPath }.toSet())
        val archive = temp.newFile()
        ZipOutputStream(archive.outputStream()).use { zip ->
            assertEquals(saves.size, GameSaveManager.writeZipContents(data, data, zip, mutableSetOf(), exclude, strict = true))
        }
        assertEquals(SaveContentHash.files(data, files), SaveContentHash.archive(archive))
        val extracted = temp.newFolder()
        archive.inputStream().use { GameSaveManager.extractZip(it, extracted) }
        assertEquals(extracted, GameSaveManager.unwrapOuterDirs(extracted, EngineType.AGE))
        extracted.resolve("tyn-launch.json").writeText("foreign")
        extracted.resolve("mods").mkdir()
        extracted.resolve("mods/other.lua").writeText("foreign")
        data.resolve("SAVE/SAVE00.DAT").writeText("changed")
        data.resolve("SAVE/SAVE01.DAT").writeText("stale")
        val restore = { backup: File, target: File ->
            GameSaveManager.restoreExcludedContents(backup, target, exclude, rejectExisting = true)
        }
        assertEquals(saves.size, GameSaveManager.importSaveDirectory(data, exclude, restore) { extracted })
        saves.forEach { assertEquals(it, data.resolve(it).readText()) }
        assertFalse(data.resolve("SAVE/SAVE01.DAT").exists())
        assertFalse(data.resolve("mods/other.lua").exists())
        assertEquals(saves.size, GameSaveManager.deleteSaveDirectory(data, exclude, restore))
        assertFalse(data.resolve("SAVE/.ome-recovery").exists())
        local.forEach { assertEquals(it, data.resolve(it).readText()) }
        assertEquals("game", resource.readText())
    }

    @Test
    fun unwrapsOnlyDataRootAndRefusesNativeHostBackupsBeforeReplacingProgress() {
        val extracted = temp.newFolder()
        val wrapped = extracted.resolve("ome-data").apply { mkdir() }
        wrapped.resolve("custom").mkdir()
        wrapped.resolve("custom/SAVE00.DAT").writeText("slot")
        assertEquals(wrapped, GameSaveManager.unwrapOuterDirs(extracted, EngineType.AGE))
        assertEquals(wrapped, GameSaveManager.unwrapOuterDirs(wrapped, EngineType.AGE))
        val data = temp.newFolder()
        val old = data.resolve("SAVE.DAT").apply { writeText("old") }
        val archive = temp.newFolder()
        listOf("ome-game.txt", "manifest.txt", "SAVE00.DAT").forEach { archive.resolve(it).writeText(it) }
        val failure = assertThrows(GameSaveException::class.java) {
            GameSaveManager.importSaveDirectory(data, exclude) {
                GameSaveManager.unwrapOuterDirs(archive, EngineType.AGE)
            }
        }
        assertEquals(SaveErrorCode.AGE_HOST_ARCHIVE, failure.code)
        assertEquals("old", old.readText())
    }
}
