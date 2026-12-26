package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EngineScannerQlieTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun parsesAllSupportedFilePackTrailerVersions() {
        for (version in listOf("FilePackVer1.0", "FilePackVer2.0", "FilePackVer3.0", "FilePackVer3.1")) {
            val pack = syntheticPack(version, fileCount = 42L, indexOffset = 128L, bodyBytes = 256)
            val trailer = QliePackProbe.parseTrailer(pack.takeLast(QliePackProbe.TRAILER_LEN).toByteArray(), pack.size.toLong())
            assertNotNull("Expected valid trailer for $version", trailer)
            assertEquals(version, trailer!!.version)
            assertEquals(42L, trailer.fileCount)
            assertEquals(128L, trailer.indexOffset)
        }
    }

    @Test
    fun rejectsInvalidTrailers() {
        assertNull(QliePackProbe.parseTrailer(null, 100L))
        assertNull(QliePackProbe.parseTrailer(ByteArray(QliePackProbe.TRAILER_LEN - 1), 100L))
        // Unsupported version
        val badVer = syntheticPack("FilePackVer4.0", fileCount = 1L, indexOffset = 0L, bodyBytes = 64)
        assertNull(QliePackProbe.parseTrailer(badVer.takeLast(28).toByteArray(), badVer.size.toLong()))
        // Zero file count
        val zeroCount = syntheticPack("FilePackVer3.1", fileCount = 0L, indexOffset = 0L, bodyBytes = 64)
        assertNull(QliePackProbe.parseTrailer(zeroCount.takeLast(28).toByteArray(), zeroCount.size.toLong()))
        // Excessively large file count
        val hugeCount = syntheticPack("FilePackVer3.1", fileCount = QliePackProbe.MAX_FILE_COUNT + 1L, indexOffset = 0L, bodyBytes = 64)
        assertNull(QliePackProbe.parseTrailer(hugeCount.takeLast(28).toByteArray(), hugeCount.size.toLong()))
        // Out-of-bounds index offset (>= fileSize - 28)
        val oobOffset = syntheticPack("FilePackVer3.1", fileCount = 3L, indexOffset = 64L, bodyBytes = 64)
        assertNull(QliePackProbe.parseTrailer(oobOffset.takeLast(28).toByteArray(), oobOffset.size.toLong()))
        // Negative index offset
        val negOffset = syntheticPack("FilePackVer3.1", fileCount = 3L, indexOffset = -1L, bodyBytes = 64)
        assertNull(QliePackProbe.parseTrailer(negOffset.takeLast(28).toByteArray(), negOffset.size.toLong()))
    }

    @Test
    fun detectsRootPackAndGameDataPackLayoutsCaseInsensitively() {
        val rootPackDir = temporaryFolder.newFolder("qlie_root_pack")
        rootPackDir.resolve("data0.pack").writeBytes(syntheticPack("FilePackVer3.1", 10L, 32L, 128))
        val d1 = EngineScanner.detectEngine(rootPackDir)
        assertEquals(EngineType.QLIE, d1.engine)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, d1.launchTarget)
        assertEquals("internal.qlie", d1.externalModuleAlias)

        val gameDataParent = temporaryFolder.newFolder("qlie_gamedata_layout")
        val gameData = File(gameDataParent, "gamedata").apply { mkdir() }
        gameData.resolve("DATA1.PACK").writeBytes(syntheticPack("FilePackVer3.0", 5L, 16L, 96))
        val d2 = EngineScanner.detectEngine(gameDataParent)
        assertEquals(EngineType.QLIE, d2.engine)
        assertEquals("internal.qlie", d2.externalModuleAlias)
    }

    @Test
    fun rejectsFakePackAndWrapperParentDirectory() {
        val fakeDir = temporaryFolder.newFolder("fake_pack")
        fakeDir.resolve("data0.pack").writeBytes(("PK\u0003\u0004" + "x".repeat(120)).toByteArray(Charsets.US_ASCII))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(fakeDir).engine)

        val outer = temporaryFolder.newFolder("outer_wrapper")
        val child = File(outer, "nested_qlie").apply { mkdir() }
        child.resolve("data0.pack").writeBytes(syntheticPack("FilePackVer2.0", 4L, 16L, 64))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(outer).engine)
        assertEquals(EngineType.QLIE, EngineScanner.detectEngine(child).engine)

        // Empty/stub .pack files (< 28 bytes) must not consume the 16-file probe budget.
        val stubFlood = temporaryFolder.newFolder("stub_flood_qlie")
        for (i in 0 until 20) {
            stubFlood.resolve("data$i.pack").writeBytes(ByteArray(4))
        }
        stubFlood.resolve("data99.pack").writeBytes(syntheticPack("FilePackVer3.1", 3L, 8L, 64))
        assertEquals(EngineType.QLIE, EngineScanner.detectEngine(stubFlood).engine)
    }

    @Test
    fun qlieBeatsHtmlManualAndRuffleWhileBuiltInEnginesRetainPriority() {
        val withManual = temporaryFolder.newFolder("qlie_with_html")
        withManual.resolve("index.html").writeText("<html><body>Manual</body></html>")
        withManual.resolve("intro.swf").writeBytes("FWS\u0009".toByteArray(Charsets.US_ASCII) + ByteArray(32))
        val gd = File(withManual, "GameData").apply { mkdir() }
        gd.resolve("data0.pack").writeBytes(syntheticPack("FilePackVer3.1", 8L, 16L, 128))
        assertEquals(EngineType.QLIE, EngineScanner.detectEngine(withManual).engine)

        // Built-in Kirikiri takes priority if a directory already carries an XP3 archive.
        val krkr = temporaryFolder.newFolder("krkr_with_stray_pack")
        krkr.resolve("data.xp3").writeBytes("XP3\r\n \n\u001a\u008b\u0067\u0001".toByteArray(Charsets.ISO_8859_1) + ByteArray(64))
        krkr.resolve("data0.pack").writeBytes(syntheticPack("FilePackVer3.1", 2L, 8L, 64))
        assertEquals(EngineType.KIRIKIRI, EngineScanner.detectEngine(krkr).engine)

        // Existing exclusive external engines (Majiro / N2System / AI5WIN) retain priority over QLIE.
        val majiro = temporaryFolder.newFolder("majiro_with_pack")
        majiro.resolve("start.mjo").writeBytes(ByteArray(16))
        majiro.resolve("data0.pack").writeBytes(syntheticPack("FilePackVer3.1", 2L, 8L, 64))
        assertEquals(EngineType.MAJIRO, EngineScanner.detectEngine(majiro).engine)

        val n2 = temporaryFolder.newFolder("n2_with_pack")
        for (rel in listOf("nss/boot.nss", "cg.npa", "system.npa", "bgm.afs", "voice.afs")) {
            n2.resolve(rel).apply {
                parentFile?.mkdirs()
                createNewFile()
            }
        }
        n2.resolve("data0.pack").writeBytes(syntheticPack("FilePackVer3.1", 2L, 8L, 64))
        assertEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(n2).engine)

        val ai5 = temporaryFolder.newFolder("ai5_with_pack")
        ai5.resolve("AI5WIN.INI").writeText("[CONFIG]\r\nTITLE=DOUKYUSEI\r\nSTARTMES=start.mes\r\n")
        ai5.resolve("MES.ARC").createNewFile()
        ai5.resolve("data0.pack").writeBytes(syntheticPack("FilePackVer3.1", 2L, 8L, 64))
        assertEquals(EngineType.AI5WIN, EngineScanner.detectEngine(ai5).engine)
    }

    @Test
    fun qlieBeatsRuffleWithoutChildDirectory() {
        val rootOnly = temporaryFolder.newFolder("qlie_root_with_html_and_swf")
        rootOnly.resolve("index.html").writeText("<html><body>Manual</body></html>")
        rootOnly.resolve("intro.swf").writeBytes("FWS\u0009".toByteArray(Charsets.US_ASCII) + ByteArray(32))
        rootOnly.resolve("data0.pack").writeBytes(syntheticPack("FilePackVer3.1", 8L, 16L, 128))
        assertEquals(EngineType.QLIE, EngineScanner.detectEngine(rootOnly).engine)
    }

    @Test
    fun rejectsUnknownSizeCorruptOffsetAndSkipsUnknownSizeShortStubsWithoutConsumingQuota() {
        // 1. Unknown SAF COLUMN_SIZE (sizeOf == null) must still enforce indexOffset < actualFileSize - 28.
        val corrupt = syntheticPack("FilePackVer3.1", fileCount = 1L, indexOffset = 1000L, bodyBytes = 64)
        val corruptResult = QliePackProbe.isValidQlieDirectory(
            packCandidates = listOf("data0.pack" to corrupt),
            tailOf = { bytes ->
                QliePackProbe.TailSample(
                    bytes.takeLast(QliePackProbe.TRAILER_LEN).toByteArray(),
                    bytes.size.toLong(),
                )
            },
            sizeOf = { null },
        )
        assertFalse(corruptResult)

        // 2. 16+ unknown-size 4-byte stubs must NOT exhaust the 16-probe quota before valid data99.pack.
        val valid = syntheticPack("FilePackVer3.1", fileCount = 3L, indexOffset = 8L, bodyBytes = 64)
        val candidates = (0 until 18).map { i -> "data$i.pack" to ByteArray(4) } + ("data99.pack" to valid)
        val stubFloodResult = QliePackProbe.isValidQlieDirectory(
            packCandidates = candidates,
            tailOf = { bytes ->
                val tail = if (bytes.size >= QliePackProbe.TRAILER_LEN) {
                    bytes.takeLast(QliePackProbe.TRAILER_LEN).toByteArray()
                } else {
                    null
                }
                QliePackProbe.TailSample(tail, bytes.size.toLong())
            },
            sizeOf = { null },
        )
        assertTrue(stubFloodResult)

        // 3. 16 normal-sized (>= 28 bytes) invalid .pack files DO exhaust the 16-probe cap.
        val invalidNormal = ByteArray(64) { 0x55 }
        val cappedCandidates = (0 until QliePackProbe.MAX_PROBED_PACKS).map { i ->
            "data$i.pack" to invalidNormal
        } + ("script.pack" to valid)
        val cappedResult = QliePackProbe.isValidQlieDirectory(
            packCandidates = cappedCandidates,
            tailOf = { bytes ->
                QliePackProbe.TailSample(
                    bytes.takeLast(QliePackProbe.TRAILER_LEN).toByteArray(),
                    bytes.size.toLong(),
                )
            },
            sizeOf = { it.size.toLong() },
        )
        assertFalse(cappedResult)
    }

    private fun syntheticPack(version: String, fileCount: Long, indexOffset: Long, bodyBytes: Int): ByteArray {
        val out = ByteArray(bodyBytes + QliePackProbe.TRAILER_LEN)
        val start = bodyBytes
        val magic = version.toByteArray(Charsets.US_ASCII)
        System.arraycopy(magic, 0, out, start, minOf(magic.size, 16))
        out[start + 16] = (fileCount and 0xFF).toByte()
        out[start + 17] = ((fileCount ushr 8) and 0xFF).toByte()
        out[start + 18] = ((fileCount ushr 16) and 0xFF).toByte()
        out[start + 19] = ((fileCount ushr 24) and 0xFF).toByte()
        for (i in 0 until 8) {
            out[start + 20 + i] = ((indexOffset ushr (i * 8)) and 0xFF).toByte()
        }
        return out
    }
}
