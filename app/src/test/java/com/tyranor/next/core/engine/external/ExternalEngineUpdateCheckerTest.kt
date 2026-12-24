package com.tyranor.next.core.engine.external

import com.tyranor.next.core.net.HttpJsonResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalEngineUpdateCheckerTest {
    private val source = ImpactoExternalEngineModule.distribution.source

    @Test
    fun n2SystemUsesThePublishedTagAndApk() {
        val source = requireNotNull(N2SystemExternalEngineModule.updateSource)
        val published = release(tag = "v0.1.0", asset = "Tyranor-Next-N2System.apk")
        assertEquals("0.1.0", ExternalEngineUpdateChecker.versionFromRelease(source, published))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, release()))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, release(tag = "v0.1.0", asset = "LICENSE")))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, published.put("prerelease", true)))
    }

    @Test
    fun ai5WinUsesThePublishedTagAndFixedAssetName() {
        val source = requireNotNull(Ai5ExternalEngineModule.updateSource)
        val published = release(tag = "v0.1.2", asset = "Tyranor-Next-AI5WIN.apk")
        assertEquals("0.1.2", ExternalEngineUpdateChecker.versionFromRelease(source, published))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, release()))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, release(tag = "v0.1.2", asset = "LICENSE")))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, published.put("prerelease", true)))
    }

    @Test
    fun releaseTagMatchesTheHostVersionAndRequiresAnApk() {
        assertEquals("https://github.com/SIRENA-Core/Tyranor-Next-MAGES/releases", source.releasesUrl)
        assertEquals("0.3.1", ExternalEngineUpdateChecker.versionFromRelease(source, release()))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, release(tag = "v0.3.1")))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, release(tag = "impacto-host-0.3.1-rc1")))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, release(asset = "source.zip")))
    }

    @Test
    fun draftAndPrereleaseAreNotOffered() {
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, release().put("draft", true)))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(source, release().put("prerelease", true)))
    }

    @Test
    fun onlyStrictlyNewerNumericVersionsAreUpdates() {
        assertTrue(ExternalEngineUpdateChecker.isNewerVersion("0.3.10", "0.3.9"))
        assertTrue(ExternalEngineUpdateChecker.isNewerVersion("0.4", "0.3.10"))
        assertFalse(ExternalEngineUpdateChecker.isNewerVersion("0.3.1", "0.3.1"))
        assertFalse(ExternalEngineUpdateChecker.isNewerVersion("0.3.1.0", "0.3.1"))
        assertFalse(ExternalEngineUpdateChecker.isNewerVersion("0.3.1", "0.4.0"))
        assertFalse(ExternalEngineUpdateChecker.isNewerVersion("0.3.1", "0.2.0-dev"))
    }

    @Test
    fun overlappingEntrancesShareOneReleaseButCompareTheirOwnInstalledVersions() = runBlocking {
        var now = 0L
        val cache = ExternalEngineUpdateChecker.CachedRelease(source) { now }
        val response = CompletableDeferred<HttpJsonResult>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            cache.check("0.2.0") { response.await() }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            cache.check("0.3.1") { error("duplicate request") }
        }
        response.complete(HttpJsonResult(200, release()))
        assertEquals(ExternalEngineUpdate("0.2.0", "0.3.1"), first.await())
        assertNull(second.await())
        now = 30 * 60_000L
        assertNull(cache.check("0.3.1") { HttpJsonResult(404, null) })
        now += 59_999L
        assertNull(cache.check("0.3.1") { error("premature retry") })
        now++
        val update = cache.check("0.3.1") { HttpJsonResult(200, release(tag = "impacto-host-0.3.2")) }
        assertEquals("0.3.2", update?.latestVersion)
    }

    private fun release(tag: String = "impacto-host-0.3.1", asset: String = "Tyranor-Next-MAGES.apk"): JSONObject =
        JSONObject().put("tag_name", tag).put("assets", JSONArray().put(JSONObject().put("name", asset)))
}
