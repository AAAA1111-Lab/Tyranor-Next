package com.tyranor.next.core.game.save

import com.tyranor.next.core.engine.EngineType
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * MZ 存档同步的**全量**文件覆盖：`config` / `file0` / `file1` / `file2` / `global`。
 *
 * 既有的 MZ 同步用例只用了 `global` + `file1` 两个文件，掩盖了一类风险：MZ 的
 * `config`（游戏设置）与 `global`（槽位列表）不是「存档位」，若槽位归一或配对把它们
 * 与 `fileN` 混在一起，就会「只同步了存档位，丢掉设置与槽位列表」，或在同一次同步里
 * 互相覆盖。这里一次性把四类文件都放进去，验证每个槽位各自独立成对。
 */
class RpgSaveSyncMzAllFilesTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    /** MZ 的落盘键全集；`file0` 是自动存档位，容易被 `file\d+` 的正则漏掉。 */
    private val keys = listOf("config", "file0", "file1", "file2", "global")

    private fun store(): RpgSaveSyncState =
        RpgSaveSyncState(temporaryFolder.newFolder("state-" + System.nanoTime()))

    private fun dirs(): Pair<File, File> =
        temporaryFolder.newFolder("save") to temporaryFolder.newFolder("savedata")

    private fun File.writeAt(name: String, content: String, mtime: Long): File {
        val f = resolve(name)
        f.writeText(content)
        f.setLastModified(mtime)
        return f
    }

    @Test
    fun unreadableLocalIndexCountsAsFailureWithoutReplacingIt() {
        val (standard, tyranor) = dirs()
        standard.resolve("file1.rmmzsave").writeBytes(pcBytes("{}"))
        val index = tyranor.writeAt("global.bin", "broken", 1000)
        val result = RpgSaveFormatConverter.convert(tyranor, listOf(standard), EngineType.RPG_MZ)
        assertEquals(1, result.converted)
        assertEquals(1, result.failed)
        assertEquals("broken", index.readText())
    }

    @Test
    fun skippedLocalSlotRecoversItsMissingIndexFromLocalProgress() {
        val (standard, tyranor) = dirs()
        standard.resolve("file1.rmmzsave").writeBytes(pcBytes("{}"))
        val save = """{"system":{"_framesOnSave":7200},"party":{"_actors":[]}}"""
        tyranor.resolve("file1.bin").writeText(save)
        val result = RpgSaveFormatConverter.convert(tyranor, listOf(standard), EngineType.RPG_MZ)
        assertEquals(1, result.skipped)
        assertEquals(0, result.failed)
        val index = JSONArray(tyranor.resolve("global.bin").readText())
        assertEquals("00:02:00", index.getJSONObject(1).getString("playtime"))
    }

    @Test
    fun brokenLocalSlotIsPreservedBeforeAutomaticRecoveryOnly() {
        val (standard, tyranor) = dirs()
        val state = store()
        val bin = tyranor.writeAt("file1.bin", "broken", 1000)
        val pc = standard.writeAt("file1.rmmzsave", "bad", 9000)
        fun sync(manual: Boolean) = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, state, "g", manual)
        assertEquals(1, sync(false).failed)
        pc.writeBytes(pcBytes("{}"))
        assertEquals(1, sync(true).failed)
        assertEquals("broken", bin.readText())
        assertEquals("{}", pc.readPc())
        assertEquals(0, sync(false).failed)
        assertEquals("{}", bin.readText())
        assertEquals("broken", tyranor.resolve("original").listFiles()!!.single().readText())
    }

    @Test
    fun newerLocalProgressReplacesAndArchivesBrokenStandardEvenAfterFirstSync() {
        val (standard, tyranor) = dirs()
        val state = store()
        tyranor.writeAt("file1.bin", "{}", 9000)
        fun sync() = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, state, "g")
        assertEquals(0, sync().failed)
        val pc = standard.writeAt("file1.rmmzsave", "broken", 1000)
        assertEquals(1, sync().toStandard)
        assertEquals("{}", pc.readPc())
        assertEquals("broken", standard.resolve("deleted/file1.rmmzsave").readText())
    }

    @Test
    fun manualSelectionNormalizesEveryEquivalentCopy() {
        val (standard, tyranor) = dirs()
        tyranor.writeAt("file1.bin", "{}", 9000)
        val plain = standard.writeAt("file1.rmmzsave", "{}", 1000)
        val raw = standard.resolve("file1_1.rmmzsave")
        raw.writeBytes(pcBytes("{}").decodeToString().toByteArray(Charsets.ISO_8859_1))
        val result = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, store(), "g", true)
        assertEquals(0, result.failed)
        assertEquals("{}", plain.readPc())
        assertEquals("{}", raw.readPc())
    }

    @Test
    fun indexOnlyRepairReportsChangeOnce() {
        val (standard, tyranor) = dirs()
        val state = store()
        val json = """{"system":{},"party":{"_actors":[]}}"""
        for ((key, value) in mapOf("file1" to json, "global" to "[]")) {
            tyranor.resolve("$key.bin").writeText(value)
            standard.resolve("$key.rmmzsave").writeBytes(pcBytes(value))
        }
        fun sync() = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, state, "g")
        assertEquals(1, sync().changed)
        assertEquals(0, sync().changed)
    }

    @Test
    fun retryAfterPartialIndexCommitKeepsMergedPluginData() {
        val (standard, tyranor) = dirs()
        val state = store()
        val merged = """[null,{"plugin":"merged"}]"""
        val old = """[null,{"plugin":"old"}]"""
        tyranor.writeAt("file1.bin", "{}", 3000)
        standard.writeAt("file1.rmmzsave", pcBytes("{}").decodeToString(), 3000)
        val local = tyranor.writeAt("global.bin", merged, 1000)
        val pc = standard.writeAt("global.rmmzsave", pcBytes(old).decodeToString(), 9000)
        val index = RpgMzGlobalInfo(pc, local)
        index.select("file1", standardWins = false)
        local.writeText(old)
        val blocked = standard.resolve("blocked").apply { mkdir() }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { index.repair(tyranor, blocked, state.pendingMzIndex("g")) }
        assertEquals(merged, local.readText())
        val result = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, state, "g")
        assertEquals(0, result.failed)
        assertEquals(merged, pc.readPc())
        assertEquals(merged, local.readText())
    }

    @Test
    fun pendingIndexDoesNotOverwriteAnotherVersion() {
        val (standard, tyranor) = dirs()
        val pending = store().pendingMzIndex("g")
        val local = tyranor.writeAt("global.bin", "[null,{}]", 1000)
        val pc = standard.writeAt("global.rmmzsave", pcBytes("[]").decodeToString(), 9000)
        val index = RpgMzGlobalInfo(pc, local)
        index.select("file1", standardWins = false)
        local.writeText("[]")
        val blocked = standard.resolve("blocked").apply { mkdir() }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { index.repair(tyranor, blocked, pending) }
        val newer = """[null,{"plugin":"newer"}]"""
        pc.writeBytes(pcBytes(newer))
        assertTrue(!RpgMzGlobalInfo.resume(tyranor, pc, pending))
        assertTrue(!pending.exists())
        assertEquals(newer, pc.readPc())
    }

    @Test
    fun oversizedDuplicateDoesNotDisplaceValidCanonicalSave() {
        val (standard, tyranor) = dirs()
        standard.resolve("file1.rmmzsave").writeBytes(pcBytes("{}"))
        val duplicate = standard.resolve("file1_1.rmmzsave")
        java.io.RandomAccessFile(duplicate, "rw").use { it.setLength(com.core.rpgmaker.RpgSaveLimits.MAX_SAVE_BYTES + 1) }
        val result = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, store(), "g")
        assertEquals(0, result.failed)
        assertEquals("{}", tyranor.resolve("file1.bin").readText())
    }

    private fun slotJson(side: String, key: String): String {
        val entry = """{"id":"$side-$key"}"""
        return if (key == "global") "[null,$entry]" else entry
    }

    @Test
    fun unreadableLocalIndexCountsAsFailureWithoutReplacingIt() {
        val (standard, tyranor) = dirs()
        standard.resolve("file1.rmmzsave").writeBytes(pcBytes("{}"))
        val index = tyranor.writeAt("global.bin", "broken", 1000)
        val result = RpgSaveFormatConverter.convert(tyranor, listOf(standard), EngineType.RPG_MZ)
        assertEquals(1, result.converted)
        assertEquals(1, result.failed)
        assertEquals("broken", index.readText())
    }

    @Test
    fun skippedLocalSlotRecoversItsMissingIndexFromLocalProgress() {
        val (standard, tyranor) = dirs()
        standard.resolve("file1.rmmzsave").writeBytes(pcBytes("{}"))
        val save = """{"system":{"_framesOnSave":7200},"party":{"_actors":[]}}"""
        tyranor.resolve("file1.bin").writeText(save)
        val result = RpgSaveFormatConverter.convert(tyranor, listOf(standard), EngineType.RPG_MZ)
        assertEquals(1, result.skipped)
        assertEquals(0, result.failed)
        val index = JSONArray(tyranor.resolve("global.bin").readText())
        assertEquals("00:02:00", index.getJSONObject(1).getString("playtime"))
    }

    @Test
    fun brokenLocalSlotIsPreservedBeforeAutomaticRecoveryOnly() {
        val (standard, tyranor) = dirs()
        val state = store()
        val bin = tyranor.writeAt("file1.bin", "broken", 1000)
        val pc = standard.writeAt("file1.rmmzsave", "bad", 9000)
        fun sync(manual: Boolean) = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, state, "g", manual)
        assertEquals(1, sync(false).failed)
        pc.writeBytes(pcBytes("{}"))
        assertEquals(1, sync(true).failed)
        assertEquals("broken", bin.readText())
        assertEquals("{}", pc.readPc())
        assertEquals(0, sync(false).failed)
        assertEquals("{}", bin.readText())
        assertEquals("broken", tyranor.resolve("original").listFiles()!!.single().readText())
    }

    private fun slotJson(side: String, key: String): String {
        val entry = """{"id":"$side-$key"}"""
        return if (key == "global") "[null,$entry]" else entry
    }

    private fun pcBytes(json: String): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()
        DeflaterOutputStream(buffer).use { it.write(json.encodeToByteArray()) }
        return buffer.toString("ISO-8859-1").encodeToByteArray()
    }

    private fun File.readPc(): String =
        InflaterInputStream(readText().toByteArray(Charsets.ISO_8859_1).inputStream()).use {
            it.readBytes().decodeToString()
        }

    @Test
    fun pcTextAndPlainJsonConvergeWithSparseIndex() {
        val (standard, tyranor) = dirs()
        val state = store()
        val json = """{"system":{"_framesOnSave":3600},"party":{"_actors":[]},"map":{},"name":"测试"}"""
        standard.resolve("file3.rmmzsave").writeBytes(pcBytes(json))
        tyranor.resolve("global.bin").writeText("""[null,{"title":"游戏","plugin":42}]""")
        tyranor.resolve("config.bin").writeText("""{"volume":80}""")
        fun sync() = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, state, "g")
        assertEquals(0, sync().failed)
        assertEquals(json, tyranor.resolve("file3.bin").readText())
        assertEquals("""{"volume":80}""", standard.resolve("config.rmmzsave").readPc())
        val global = tyranor.resolve("global.bin").readText()
        assertEquals(global, standard.resolve("global.rmmzsave").readPc())
        val index = JSONArray(global)
        assertEquals(42, index.getJSONObject(1).getInt("plugin"))
        assertTrue(index.isNull(2))
        assertEquals("00:01:00", index.getJSONObject(3).getString("playtime"))
        val again = sync()
        assertEquals(0, again.failed + again.toStandard + again.toTyranor + again.imported + again.exported)
    }

    @Test
    fun damagedPcSaveDoesNotReplaceWorkingSlot() {
        val (standard, tyranor) = dirs()
        val bin = tyranor.writeAt("file1.bin", "{}", 1000)
        standard.writeAt("file1.rmmzsave", "broken", 9000)
        assertEquals(1, RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, store(), "g").failed)
        assertEquals("{}", bin.readText())
    }

    /** 标准侧全部就位、Tyranor 侧为空：每个文件都要各自导入，且落到同名 `.bin`。 */
    @Test
    fun importsEveryMzFileIndependently() {
        val (standard, tyranor) = dirs()
        keys.forEachIndexed { index, key ->
            standard.writeAt("$key.rmmzsave", slotJson("STD", key), 1_000L + index)
        }

        val result = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, store(), "g")

        assertEquals("五个标准存档都要导入", keys.size, result.imported)
        assertEquals(0, result.failed)
        for (key in keys) {
            val bin = tyranor.resolve("$key.bin")
            assertTrue("$key.bin 必须生成", bin.isFile)
            assertEquals("$key 的内容必须对应自己的标准文件（不能被别的键覆盖）", slotJson("STD", key), bin.readText())
            // 标准侧保留，供 PC 使用
            assertTrue("$key.rmmzsave 必须留在标准侧", standard.resolve("$key.rmmzsave").isFile)
        }
    }

    /** Tyranor 侧全部就位、标准侧为空：每个文件都要各自导出成 `.rmmzsave`。 */
    @Test
    fun exportsEveryMzFileIndependently() {
        val (standard, tyranor) = dirs()
        keys.forEachIndexed { index, key ->
            tyranor.writeAt("$key.bin", slotJson("TYR", key), 1_000L + index)
        }

        val result = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, store(), "g")

        assertEquals("五个 Tyranor 存档都要导出", keys.size, result.exported)
        assertEquals(0, result.failed)
        for (key in keys) {
            val std = standard.resolve("$key.rmmzsave")
            assertTrue("$key.rmmzsave 必须生成", std.isFile)
            assertEquals("$key 的内容必须对应自己的 Tyranor 文件", slotJson("TYR", key), std.readPc())
            assertTrue("$key.bin 必须留在 Tyranor 侧", tyranor.resolve("$key.bin").isFile)
        }
    }

    /** 两侧同时有新内容：每个槽位按自己的时间各自决胜，不能互相干扰。 */
    @Test
    fun eachMzSlotResolvesIndependently() {
        val (standard, tyranor) = dirs()
        // config / file0 标准侧更新 → 导入；file1 / global Tyranor 侧更新 → 导出
        standard.writeAt("config.rmmzsave", """{"id":"STD-config"}""", 9_000)
        tyranor.writeAt("config.bin", """{"id":"TYR-config"}""", 1_000)
        standard.writeAt("file0.rmmzsave", """{"id":"STD-file0"}""", 9_000)
        tyranor.writeAt("file0.bin", """{"id":"TYR-file0"}""", 1_000)

        tyranor.writeAt("file1.bin", """{"id":"TYR-file1"}""", 9_000)
        standard.writeAt("file1.rmmzsave", """{"id":"STD-file1"}""", 1_000)
        tyranor.writeAt("global.bin", slotJson("TYR", "global"), 9_000)
        standard.writeAt("global.rmmzsave", slotJson("STD", "global"), 1_000)

        val result = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, store(), "g")

        // 这四个槽位两侧都存在：按较新旧覆盖，计入 toTyranor / toStandard，
        // 而不是 imported / exported（后两者是「只在一侧存在」的计数）。
        assertEquals("标准侧更新的两个槽位应被导入", 2, result.toTyranor)
        assertEquals("Tyranor 侧更新的两个槽位应被导出", 2, result.toStandard)
        assertEquals(0, result.failed)

        assertEquals("""{"id":"STD-config"}""", tyranor.resolve("config.bin").readText())
        assertEquals("""{"id":"STD-file0"}""", tyranor.resolve("file0.bin").readText())
        assertEquals("""{"id":"TYR-file1"}""", standard.resolve("file1.rmmzsave").readPc())
        assertEquals(slotJson("TYR", "global"), standard.resolve("global.rmmzsave").readPc())
    }

    /**
     * 删除某个存档位时不能被 `global`/`config` 的同步顺手复活：
     * 删掉 `file2` 后，其余四个文件仍应正常存在，`file2` 不再被重新创建。
     */
    @Test
    fun deletingOneSlotDoesNotResurrectOrDisturbOthers() {
        val (standard, tyranor) = dirs()
        keys.forEach { key -> tyranor.writeAt("$key.bin", slotJson("TYR", key), 1_000) }
        RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, store(), "g")

        // 用户删掉第 2 存档位（两侧都删），再同步
        tyranor.resolve("file2.bin").delete()
        standard.resolve("file2.rmmzsave").delete()

        val result = RpgSaveSync.sync(standard, tyranor, EngineType.RPG_MZ, store(), "g")

        assertEquals("删除不应被当作需要重新导入/导出", 0, result.imported)
        assertEquals(0, result.exported)
        assertTrue("file2 不应被复活（Tyranor 侧）", !tyranor.resolve("file2.bin").exists())
        assertTrue("file2 不应被复活（标准侧）", !standard.resolve("file2.rmmzsave").exists())
        // 其余槽位不受影响
        for (key in keys.filter { it != "file2" }) {
            assertTrue("$key.bin 应保持存在", tyranor.resolve("$key.bin").isFile)
            assertTrue("$key.rmmzsave 应保持存在", standard.resolve("$key.rmmzsave").isFile)
        }
    }
}