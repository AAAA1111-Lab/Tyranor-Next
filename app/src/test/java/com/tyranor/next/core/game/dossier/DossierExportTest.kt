package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.notes.GameNotes
import com.tyranor.next.core.game.playtime.PlaytimeDay
import com.tyranor.next.core.game.playtime.PlaytimeRecordSnapshot
import com.tyranor.next.ui.dossier.GameDossierActivity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DossierExportTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val game = ScanGame(
        title = "离线游戏", uri = "/storage/emulated/0/games/gone", engine = EngineType.ONS, launchTarget = "arc.nsa",
        vndbId = "v7", launchFile = "0.txt", openTime = 1_000L,
        titles = GameTitles(custom = "收藏名"),
    )

    private fun export(content: DossierExport): Map<String, ByteArray> {
        val bytes = ByteArrayOutputStream().also { content.writeTo(it) }.toByteArray()
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes()
            }
        }
        return entries
    }

    private fun content(saves: List<Pair<File, List<File>>> = emptyList(), cover: File? = null, full: Boolean = true) =
        DossierExport(
            dossierId = "id", createdAt = 0L, detachedAt = 5L, linked = false, game = game,
            playtime = if (!full) emptyList() else listOf(
                PlaytimeRecordSnapshot(
                    "r1", "s1", game.uri, 60_000L, 100L, true, 0, days = listOf(PlaytimeDay(0L, 60_000L)),
                ),
            ),
            settings = if (full) JSONObject().put("scoped_save_dir", true) else null,
            notes = if (full) GameNotes("心得", 9L, mapOf("w" to setOf("b", "a"))) else null,
            guide = null, guideText = if (full) "攻略正文" else null, work = null,
            cover = cover, saves = saves, saveVersions = emptyList(),
        )

    @Test
    fun detachedDossierExportsEverythingTheAppManages() {
        val root = temp.newFolder("ONS-1")
        val save = File(root, "data/sub/save1.dat").apply { parentFile!!.mkdirs(); writeText("save") }
        val cover = temp.newFile("cover.png").apply { writeText("png") }
        val entries = export(content(listOf(root to listOf(save)), cover))

        val manifest = JSONObject(entries.getValue("dossier.json").decodeToString())
        assertEquals("id", manifest.getString("id"))
        assertEquals("离线游戏", manifest.getString("title"))
        assertEquals("收藏名", manifest.getJSONObject("titles").getString("custom"))
        assertEquals("0.txt", manifest.getString("launch_file"))
        assertEquals("v7", manifest.getJSONObject("bindings").getString("vndb"))
        assertEquals(60_000L, manifest.getLong("playtime_ms"))
        assertFalse(manifest.getBoolean("linked"))

        val record = JSONObject(entries.getValue("playtime.json").decodeToString()).getJSONArray("records").getJSONObject(0)
        assertEquals(60_000L, record.getJSONObject("days").getLong("1970-01-01"))
        assertTrue(JSONObject(entries.getValue("settings.json").decodeToString()).getBoolean("scoped_save_dir"))
        assertEquals("心得", JSONObject(entries.getValue("notes.json").decodeToString()).getString("text"))
        assertEquals("攻略正文", entries.getValue("guide.txt").decodeToString())
        assertEquals("png", entries.getValue("cover.png").decodeToString())
        assertEquals("save", entries.getValue("saves/1-ONS/data/sub/save1.dat").decodeToString())
        // 导出只读：源文件保持不变。
        assertEquals("save", save.readText())
    }

    @Test
    fun emptyDossierStillExportsItsIdentity() {
        assertEquals(setOf("dossier.json", "playtime.json"), export(content(full = false)).keys)
    }

    @Test
    fun suggestedFileNameIsSafe() {
        assertEquals("a_b_c.dossier.zip", GameDossierActivity.exportFileName("a/b:c"))
        assertEquals("game.dossier.zip", GameDossierActivity.exportFileName(" .. "))
    }
}
