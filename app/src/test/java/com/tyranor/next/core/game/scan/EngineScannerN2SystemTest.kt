package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.N2SystemHostContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineScannerN2SystemTest {
    @get:Rule val temp = TemporaryFolder()
    private val noah = setOf("nss/boot.nss", "cg.npa", "system.npa", "bgm.afs", "voice.afs")

    private fun fixture(files: Set<String>) = temp.newFolder().apply {
        files.forEach { path ->
            resolve(path).apply {
                parentFile.mkdirs()
                createNewFile()
            }
        }
    }

    @Test
    fun detectsNoahWithWebExtrasAndKeepsDirectoryLaunch() {
        assertEquals(N2SystemHostContract.PACKAGE, N2SystemGameCatalog.HOST_PACKAGE)
        val found = EngineScanner.detectEngine(fixture(noah + "index.html"))
        assertEquals(EngineType.N2SYSTEM, found.engine)
        assertFalse(found.unsupported)
        assertEquals(EngineScanner.N2SYSTEM_MODULE_ALIAS, found.externalModuleAlias)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, found.launchTarget)
        assertEquals(EngineType.MAJIRO, EngineScanner.detectEngine(fixture(noah + "start.mjo")).engine)
        assertTrue(ImpactoGameCatalog.candidatesFor(noah).isEmpty())
        assertEquals(null, ImpactoGameCatalog.unsupportedLayoutFor(noah))
    }

    @Test
    fun releasedProfilesRecognizePk2AndDistinguishNestedNpaMarkers() {
        val pk2 = setOf("IMAGE.PK2", "KIKOKUGAI.exe", "SCRIPT.PK2", "SOUND.PK2")
        val base = setOf("nss.npa", "cg.npa", "system.npa", "sound.npa", "voice.npa")
        val demon = base + "dx/DEMON_DEMO.ngs"
        val remake = base + setOf("nss-1.npa", "cg-1.npa", "dx/mv_pv.ngs")
        for (files in listOf(pk2, base, base + "dx/mv_ex01.ngs", demon + "db_cn.exe", remake)) {
            val found = EngineScanner.detectEngine(fixture(files))
            assertEquals(files.toString(), EngineType.N2SYSTEM, found.engine)
            assertFalse(files.toString(), found.unsupported)
        }
        assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(fixture(pk2 + "cg.npa")).engine)
        for (files in listOf(demon, remake - "dx/mv_pv.ngs")) {
            val found = EngineScanner.detectEngine(fixture(files))
            assertEquals(EngineType.N2SYSTEM, found.engine)
            assertTrue(found.unsupported)
        }
    }

    @Test
    fun incompleteProfileNeverCountsAsVerified() {
        for (files in noah.map { noah - it } + listOf(noah - "cg.npa" + "CG.NPA")) {
            val found = EngineScanner.detectEngine(fixture(files))
            assertTrue(files.toString(), found.engine != EngineType.N2SYSTEM || found.unsupported)
        }
        assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(fixture(noah + "script.mpk")).engine)
        val root = fixture(noah - "system.npa")
        root.resolve("system.npa").mkdir()
        assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(root).engine)
    }

    @Test
    fun rejectsLegacyAndStandaloneScripts() {
        for (ini in listOf("game.ini", "sys.ini")) {
            val root = fixture(setOf(ini))
            root.resolve("data.pak").writeBytes(ByteArray(0x114).apply { this[0] = 3; this[0x104] = 100 })
            assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(root).engine)
        }
        val root = fixture(setOf("nss/boot.nss"))
        assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(root).engine)
        root.resolve("nss.npa").writeBytes(byteArrayOf(78, 80, 65, 1, 0, 0, 0) + ByteArray(34))
        assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(root).engine)
    }

    @Test
    fun chaosHeadLoveChuChuIsOnlyMagesAndKiriKiriKeepsPriority() {
        val files = setOf("BG.CPK", "BGM.CPK", "CHARA.CPK", "MASK.CPK", "SCRIPT.CPK", "SE.CPK", "SYSTEM.CPK", "VOICE.CPK")
        assertFalse(N2SystemGameCatalog.matches(files))
        val found = EngineScanner.detectEngine(fixture(files))
        assertEquals(EngineType.IMPACTO, found.engine)
        assertEquals("chlcc", found.launchTarget)
        assertEquals(EngineType.KIRIKIRI, EngineScanner.detectEngine(fixture(noah + "data.xp3")).engine)
    }

    private fun scan(
        files: Set<String>,
        rules: ImpactoGameCatalog.Rules,
        previous: EngineType? = null,
        sdk: Int = 30,
    ) = EngineScanner.detectEngine(
        children = fixture(files).listFiles().orEmpty().asIterable(),
        nameOf = { it.name },
        isDirectory = { it.isDirectory },
        childrenOf = { it.listFiles().orEmpty().asIterable() },
        n2Rules = rules,
        previousEngine = { previous },
        sdk = sdk,
    )

    @Test
    fun parentLookupStaysUnderGrantedTreeIncludingVolumeRoots() {
        assertEquals("primary:", EngineScanner.externalStorageParentId("primary:", "primary:Games"))
        assertEquals("primary:Games", EngineScanner.externalStorageParentId("primary:", "primary:Games/N2"))
        assertEquals("sd:Games", EngineScanner.externalStorageParentId("sd:Games", "sd:Games/N2"))
        assertEquals(null, EngineScanner.externalStorageParentId("sd:Games", "sd:Games2/N2"))
        assertEquals(null, EngineScanner.externalStorageParentId("sd:", "primary:Games"))
        assertEquals(null, EngineScanner.externalStorageParentId("sd:", "sd:"))
    }

    @Test
    fun missingParentRequiresEvidenceFromWithinGrantedTree() {
        val root = "primary:Games"
        val id = "$root/Group/N2"
        val checked = mutableListOf<Pair<String, String>>()
        assertTrue(EngineScanner.missingFromAncestors(root, id) { parent, child ->
            checked.add(parent to child)
            if (parent == root) true else null
        })
        assertEquals(listOf("$root/Group" to id, root to "$root/Group"), checked)
        assertFalse(EngineScanner.missingFromAncestors(root, id) { _, _ -> null })
        assertFalse(EngineScanner.missingFromAncestors(root, id) { parent, _ -> if (parent == root) false else null })
        assertFalse(EngineScanner.missingFromAncestors(root, root) { _, _ -> error("outside grant") })
    }

    @Test(expected = java.util.concurrent.CancellationException::class)
    fun ancestorLookupPropagatesCancellation() {
        EngineScanner.missingFromAncestors("primary:", "primary:Games/N2") { _, _ ->
            throw java.util.concurrent.CancellationException()
        }
    }

    @Test
    fun absentFileRequiresMountedAndListableRoot() {
        val root = temp.newFolder()
        val game = root.resolve("Group/N2")
        assertFalse(EngineScanner.fileDirectoryConfirmedMissing(root, game) { "unmounted" })
        assertFalse(EngineScanner.fileDirectoryConfirmedMissing(root.resolve("Group"), game) { "mounted" })
        assertTrue(EngineScanner.fileDirectoryConfirmedMissing(root, game) { "mounted_ro" })
        assertTrue(EngineScanner.fileDirectoryConfirmedMissing(root, game) { "mounted" })
        assertTrue(game.mkdirs())
        assertFalse(EngineScanner.fileDirectoryConfirmedMissing(root, game) { "mounted" })
    }

    @Test
    fun removedProfileDoesNotTurnParentIntoWebLeaf() {
        val files = setOf("entry.npa", "index.html", "child/startup.tjs")
        val rules = ImpactoGameCatalog.Rules(emptyList(), emptyList())
        assertEquals(EngineType.UNKNOWN, scan(files, rules, EngineType.N2SYSTEM).engine)
        assertEquals(EngineType.WEB_OTHER, scan(files, rules).engine)
    }

    @Test
    fun rescanKeepsMatchingWrappersButNewDirectoriesPreferExactProfiles() {
        val rules = requireNotNull(ImpactoHostProfiles.parse(
            """{"profiles":[{"id":"new","name":"New","detect":{"allOf":["entry.npa"]}}]}"""
        ))
        val web = setOf("entry.npa", "index.html")
        val flash = web + "game.swf"
        for (sdk in 26..29) {
            assertEquals(EngineType.WEB_OTHER, scan(web, rules, sdk = sdk).engine)
            assertEquals(EngineType.RUFFLE, scan(flash, rules, sdk = sdk).engine)
            assertEquals(EngineType.N2SYSTEM, scan(setOf("entry.npa"), rules, sdk = sdk).engine)
        }
        assertEquals(EngineType.N2SYSTEM, scan(flash, rules).engine)
        assertEquals(EngineType.WEB_OTHER, scan(web, rules, EngineType.WEB_OTHER).engine)
        assertEquals(EngineType.RUFFLE, scan(flash, rules, EngineType.RUFFLE).engine)
        assertEquals(EngineType.N2SYSTEM, scan(web, rules, EngineType.RUFFLE).engine)
        assertEquals(EngineType.N2SYSTEM, scan(web - "index.html", rules, EngineType.WEB_OTHER).engine)
    }

    @Test
    fun newHostProfileCanAddAnotherDirectoryAndExclusion() {
        val rules = requireNotNull(ImpactoHostProfiles.parse(
            """{"profiles":[{"id":"new","name":"New","detect":{"allOf":["other/start"],"noneOf":["skip"]}}]}"""
        ))
        val catalog = N2SystemGameCatalog
        val installed = catalog.resolveRules(ImpactoHostProfiles.Load.Loaded(rules), catalog.rules)
        val cached = catalog.resolveRules(ImpactoHostProfiles.Load.Failed, installed)
        assertTrue(catalog.matches(setOf("other/start"), cached))
        assertFalse(catalog.matches(noah, cached))
        val fallback = catalog.resolveRules(ImpactoHostProfiles.Load.Unavailable, cached)
        assertTrue(catalog.matches(noah, fallback))
        assertFalse(catalog.matches(setOf("other/start"), fallback))
        assertEquals(setOf("other"), rules.subdirectoryNames)
        assertEquals(EngineType.N2SYSTEM, scan(setOf("other/start"), rules).engine)
        assertNotEquals(EngineType.N2SYSTEM, scan(setOf("other/Start"), rules).engine)
        assertNotEquals(EngineType.N2SYSTEM, scan(setOf("other/start", "skip"), rules).engine)
        assertTrue(N2SystemGameCatalog.matches(setOf("other/start"), rules))
        assertFalse(N2SystemGameCatalog.matches(setOf("other/start", "skip"), rules))
        assertFalse(N2SystemGameCatalog.matches(noah, rules))
    }

    @Test
    fun nestedMarkerSeparatesTwoLayoutsWithTheSameArchives() {
        val rules = requireNotNull(ImpactoHostProfiles.parse(
            """{"profiles":[
                {"id":"base","name":"Base","detect":{"allOf":["data.arc"],"noneOf":["extras/marker.dat"]}},
                {"id":"extra","name":"Extra","detect":{"allOf":["data.arc","extras/marker.dat"]}}
            ]}"""
        ))
        val base = ImpactoGameCatalog.Rules(listOf(rules.games.first()), emptyList())
        val extra = ImpactoGameCatalog.Rules(listOf(rules.games.last()), emptyList())
        val files = setOf("data.arc")
        val marked = files + "extras/marker.dat"
        assertEquals(EngineType.N2SYSTEM, scan(files, base).engine)
        assertNotEquals(EngineType.N2SYSTEM, scan(marked, base).engine)
        assertEquals(EngineType.N2SYSTEM, scan(marked, extra).engine)
        assertNotEquals(EngineType.N2SYSTEM, scan(files, extra).engine)
        assertEquals(setOf("extras"), base.subdirectoryNames)
        assertEquals(setOf("marker.dat"), base.subdirectoryEntryNames)
        assertTrue(N2SystemGameCatalog.matches(files, base))
        assertFalse(N2SystemGameCatalog.matches(files, extra))
        assertFalse(N2SystemGameCatalog.matches(marked, base))
        assertTrue(N2SystemGameCatalog.matches(marked, extra))
        assertFalse(N2SystemGameCatalog.matches(setOf("extras/marker.dat"), rules))
    }

    @Test
    fun unverifiedLayoutsKeepDirectoryLaunchWithoutStealingOtherEngines() {
        val shared = setOf("cg.npa", "system.npa")
        for (script in listOf("nss.npa", "nss/boot.nss", "NSS/BOOT.NSS")) {
            val files = shared + script
            val found = EngineScanner.detectEngine(fixture(files))
            assertTrue(found.unsupported)
            assertEquals(EngineType.N2SYSTEM, found.engine)
            assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, found.launchTarget)
            assertEquals(EngineScanner.N2SYSTEM_MODULE_ALIAS, found.externalModuleAlias)
            for (missing in files) {
                assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(fixture(files - missing)).engine)
            }
            assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(fixture(files + "SCRIPT.MPK")).engine)
            assertEquals(EngineType.KIRIKIRI, EngineScanner.detectEngine(fixture(files + "data.xp3")).engine)
            assertEquals(EngineType.MAJIRO, EngineScanner.detectEngine(fixture(files + "start.mjo")).engine)
        }
    }
}
