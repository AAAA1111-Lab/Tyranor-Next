package com.tyranor.next.core.engine.builtin

import com.core.engine.ArtemisVersion
import com.core.nativeplugin.NativeRuntimePack
import com.core.xsys4.Xs4AuditActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.builtin.BuiltinRouteBaseline.auxiliary
import com.tyranor.next.core.engine.builtin.BuiltinRouteBaseline.routes
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.playtime.GamePlaytimeRepository
import com.tyranor.next.core.settings.EffectiveEngineSettings
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class BuiltinRouteBaselineTest {
    @Test
    fun declaredActivitiesMatchAllGameAndAuxiliaryProcesses() {
        val declared = manifestProcesses()
        val mainProcessTrampolines = setOf(
            "com.core.engine.LandscapeLaunchActivity",
            "com.core.engine.ReverseLandscapeLaunchActivity",
        )
        mainProcessTrampolines.forEach { assertEquals(it, "", declared[it]) }
        val engineHosts = declared - mainProcessTrampolines
        assertEquals(19, routes.map { it.activity }.distinct().size)
        assertEquals(18, routes.map { it.process }.distinct().size)
        assertEquals(22, engineHosts.size)
        assertEquals(routes.map { it.activity }.toSet() + auxiliary.map { it.activity }, engineHosts.keys)
        routes.forEach { assertEquals(it.activity, it.process, engineHosts[it.activity]) }
        auxiliary.forEach { assertEquals(it.activity, it.process, engineHosts[it.activity]) }
        val audit = auxiliary.single { it.role == BuiltinRouteBaseline.Role.AUDIT }
        assertEquals(Xs4AuditActivity.PROCESS_SUFFIX, engineHosts[audit.activity])
        assertTrue(routes.none { it.process == audit.process })
    }

    @Test
    fun playableRoutesAreUnambiguousAndEligibleForPlaytime() {
        val engines = routes.map { it.engine }.toSet()
        assertEquals(19, engines.size)
        assertEquals(routes.size, routes.distinctBy { it.engine to it.version }.size)
        for (engine in engines) {
            assertTrue(engine.name, GamePlaytimeRepository.supports(engine))
            assertEquals(engine.name, 1, EngineLauncher.supportedEngines.count { it == engine })
        }
        routes.groupBy { it.activity to it.discriminator }.forEach { (key, cases) ->
            assertEquals(key.toString(), 1, cases.map { it.engine }.distinct().size)
        }
    }

    @Test
    fun packIdsMatchTheRuntimeInstaller() {
        val packs = with(NativeRuntimePack) {
            setOf(PACK_SIGLUS, PACK_FVP, PACK_ETHORNELL, PACK_KRKRWGPU3, PACK_XSYSTEM,
                PACK_IJK, PACK_CMVS, PACK_SYSTEMNNN, PACK_SENA)
        }
        assertEquals(routes.mapNotNull { it.pack }.toSet(), packs)
    }

    @Test
    fun officialArtemisRevisionsSelectTheExpectedActivities() {
        val official = routes.filter { it.engine == EngineType.ARTEMIS && it.version != "clean" }
        for (route in official) {
            assertEquals(route.activity, ArtemisVersion.requested(route.version)?.activityClass?.name)
        }
        assertNull(ArtemisVersion.requested("clean"))
        assertNull(ArtemisVersion.requested("invalid"))
    }

    @Test
    fun krNativeKernelFallsBackForOlderAndroidVersions() {
        fun kernel(sdk: Int) =
            EffectiveEngineSettings.resolveKrKernel("krkrwgpu3", "kirikiri2", sdk)
        assertEquals("krkrwgpu3", kernel(29))
        assertEquals("kirikiri2", kernel(28))
        // 旧版本持久化的内核取值在读取时迁移到新名称。
        assertEquals("krkrwgpu3",
            EffectiveEngineSettings.resolveKrKernel("krkrsdl3", "kirikiri2", sdkInt = 29))
        assertEquals("krkrwgpu3",
            EffectiveEngineSettings.resolveKrKernel(null, "krkrsdl3", sdkInt = 29))
    }

    private fun manifestProcesses(): Map<String, String> {
        val manifest = listOf(File("../engine"), File("engine"))
            .map { it.resolve("src/main/AndroidManifest.xml") }
            .first { it.isFile }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val activities = factory.newDocumentBuilder().parse(manifest).getElementsByTagName("activity")
        val android = "http://schemas.android.com/apk/res/android"
        return buildMap {
            for (index in 0 until activities.length) {
                val activity = activities.item(index) as Element
                val name = activity.getAttributeNS(android, "name")
                assertEquals(name, "false", activity.getAttributeNS(android, "exported"))
                assertNull(name, put(name, activity.getAttributeNS(android, "process")))
            }
        }
    }
}
