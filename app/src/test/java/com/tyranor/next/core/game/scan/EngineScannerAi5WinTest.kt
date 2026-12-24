package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineScannerAi5WinTest {
    @get:Rule val temp = TemporaryFolder()

    private fun fixture(files: Map<String, ByteArray> = emptyMap(), extraFiles: Set<String> = emptySet()) = temp.newFolder().apply {
        files.forEach { (name, bytes) ->
            resolve(name).apply {
                parentFile.mkdirs()
                writeBytes(bytes)
            }
        }
        extraFiles.forEach { name ->
            resolve(name).apply {
                parentFile.mkdirs()
                createNewFile()
            }
        }
    }

    private fun titleIni(title: String, charset: Charset): ByteArray =
        "[CONFIG]\r\nTITLE=$title\r\nSTARTMES=start.mes\r\n".toByteArray(charset)

    private val yunoIni = titleIni("この世の果てで恋を唄う少女YU-NO", Charset.forName("windows-31j"))
    private val yunoFiles = setOf("AI5WIN.EXE", "BG.ARC", "DATA.ARC", "EFFECT.ARC", "MES.ARC", "MUSIC.ARC", "FLAG00")

    @Test
    fun detectsYunoFromShiftJisTitleAndInfersProfile() {
        val root = fixture(mapOf("AI5WIN.INI" to yunoIni), yunoFiles)
        val found = EngineScanner.detectEngine(root)
        assertEquals(EngineType.AI5WIN, found.engine)
        assertEquals("yuno", found.launchTarget)
        assertEquals(EngineScanner.AI5WIN_MODULE_ALIAS, found.externalModuleAlias)
        assertEquals(96, found.confidence)
    }

    @Test
    fun detectsShuusakuAndEnglishYunoByFileName() {
        val shuu = fixture(extraFiles = setOf("syuusaku.ini", "syuusaku.exe", "graph.arc", "message.arc", "bgm.awd"))
        val found = EngineScanner.detectEngine(shuu)
        assertEquals(EngineType.AI5WIN, found.engine)
        assertEquals("shuusaku", found.launchTarget)

        val eng = fixture(extraFiles = setOf("AI5ENG.INI", "AI5WIN.EXE", "MES.ARC"))
        assertEquals("yuno-eng", EngineScanner.detectEngine(eng).launchTarget)

        val aiwin = fixture(extraFiles = setOf("aiwin.ini", "sound.arc"))
        assertEquals("shuusaku", EngineScanner.detectEngine(aiwin).launchTarget)
    }

    @Test
    fun titleMappingCoversSupportedAi5ProfilesAndFallsBackToDirectory() {
        assertEquals("isaku", Ai5WinGameCatalog.profileForTitle("Isaku98"))
        assertEquals("isaku", Ai5WinGameCatalog.profileForTitle("遺作９８"))
        assertEquals("shuusaku", Ai5WinGameCatalog.profileForTitle("臭作"))
        assertEquals("doukyuusei2", Ai5WinGameCatalog.profileForTitle("同級生２"))
        assertEquals("kakyuusei", Ai5WinGameCatalog.profileForTitle("下級生"))
        assertEquals("doukyuusei", Ai5WinGameCatalog.profileForTitle("DOUKYUSEI"))
        assertEquals("aishimai", Ai5WinGameCatalog.profileForTitle("AISHIMAI"))
        assertEquals("yuno", Ai5WinGameCatalog.profileForTitle("～この世の果てで恋を唄う少女～"))
        assertEquals("yuno", Ai5WinGameCatalog.profileForTitle("～この世の果てで恋を唄う少女YU-NO"))
        assertEquals("yuno-eng", Ai5WinGameCatalog.profileForTitle("YU-NO - The Girl that Chants Love at the Edge of the World"))
        assertEquals(null, Ai5WinGameCatalog.profileForTitle("Unknown Game"))

        val unknown = fixture(mapOf("AI5WIN.INI" to titleIni("Unknown Game", Charsets.UTF_8)), setOf("DATA.ARC"))
        val found = EngineScanner.detectEngine(unknown)
        assertEquals(EngineType.AI5WIN, found.engine)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, found.launchTarget)
    }

    @Test
    fun rootStartMesIsNotStolenByUk2WeakFallback() {
        val onlyStartMes = fixture(mapOf("AI5WIN.INI" to yunoIni), setOf("START.MES"))
        assertEquals(EngineType.AI5WIN, EngineScanner.detectEngine(onlyStartMes).engine)
        val fullWithStartMes = fixture(mapOf("AI5WIN.INI" to yunoIni), yunoFiles + "START.MES")
        val found = EngineScanner.detectEngine(fullWithStartMes)
        assertEquals(EngineType.AI5WIN, found.engine)
        assertEquals("yuno", found.launchTarget)
    }

    @Test
    fun onlyConfigSectionTitleIsUsed() {
        val ini = "[WINDOW]\r\nTITLE=Isaku98\r\n[CONFIG]\r\nTITLE=DOUKYUSEI\r\nSTARTMES=start.mes\r\n"
            .toByteArray(Charsets.UTF_8)
        val root = fixture(mapOf("AI5WIN.INI" to ini), setOf("MES.ARC"))
        assertEquals("doukyuusei", EngineScanner.detectEngine(root).launchTarget)

        val otherSectionOnly = "[WINDOW]\r\nTITLE=Isaku98\r\n".toByteArray(Charsets.UTF_8)
        val outside = fixture(mapOf("AI5WIN.INI" to otherSectionOnly), setOf("MES.ARC"))
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, EngineScanner.detectEngine(outside).launchTarget)

        // 多个 [CONFIG] TITLE 时与宿主 inih 回调一致，取最后一个。
        val repeated = "[CONFIG]\r\nTITLE=Isaku98\r\nTITLE=DOUKYUSEI\r\n".toByteArray(Charsets.UTF_8)
        assertEquals("doukyuusei", Ai5WinGameCatalog.profileFor("ai5win.ini", repeated))

        // [CONFIG] 中有 TITLE 键但值为空时不按文件名兜底。
        assertEquals(null, Ai5WinGameCatalog.profileFor("syuusaku.ini", "[CONFIG]\r\nTITLE=\r\n".toByteArray()))
        assertEquals("shuusaku", Ai5WinGameCatalog.profileFor("syuusaku.ini", ByteArray(0)))
    }

    @Test
    fun titleWithUtf8BomIsParsed() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val ini = bom + titleIni("～この世の果てで恋を唄う少女～", Charsets.UTF_8)
        val root = fixture(mapOf("AI5WIN.INI" to ini), setOf("MES.ARC"))
        assertEquals("yuno", EngineScanner.detectEngine(root).launchTarget)
    }

    @Test
    fun unmatchedTitleDoesNotForceFileNameFallback() {
        for (ini in listOf("syuusaku.ini", "aiwin.ini", "AI5ENG.INI", "AI5WIN.INI")) {
            val root = fixture(mapOf(ini to titleIni("Other Game", Charsets.UTF_8)), setOf("MES.ARC"))
            val found = EngineScanner.detectEngine(root)
            assertEquals(ini, EngineType.AI5WIN, found.engine)
            assertEquals(ini, EngineScanner.LAUNCH_TARGET_GAME_DIR, found.launchTarget)
        }
    }

    @Test
    fun requiresConfigIniAndCompanionAndKeepsOtherEnginesPriority() {
        assertNotEquals(EngineType.AI5WIN, EngineScanner.detectEngine(fixture(extraFiles = setOf("AI5WIN.INI"))).engine)
        assertNotEquals(EngineType.AI5WIN, EngineScanner.detectEngine(fixture(extraFiles = setOf("DATA.ARC", "BG.AWD"))).engine)
        // 附带根 index.html 的 AI5 目录不被通用网页入口截断。
        val withWeb = fixture(mapOf("AI5WIN.INI" to yunoIni), yunoFiles + "index.html")
        assertEquals(EngineType.AI5WIN, EngineScanner.detectEngine(withWeb).engine)
        // 既有引擎仍抢占混合目录。
        assertEquals(
            EngineType.KIRIKIRI,
            EngineScanner.detectEngine(fixture(extraFiles = setOf("syuusaku.ini", "syuusaku.exe", "data.xp3"))).engine,
        )
    }

    @Test
    fun profileForFollowsIniPriorityOrder() {
        val root = fixture(mapOf("AI5ENG.INI" to ByteArray(0)), setOf("AI5WIN.INI", "syuusaku.ini", "MES.ARC"))
        // 上游先读 AI5ENG.INI：无有效标题时按英文版 YU-NO 处理。
        assertEquals("yuno-eng", EngineScanner.detectEngine(root).launchTarget)
        assertTrue(Ai5WinGameCatalog.iniRank("ai5eng.ini")!! < Ai5WinGameCatalog.iniRank("ai5win.ini")!!)
    }
}
