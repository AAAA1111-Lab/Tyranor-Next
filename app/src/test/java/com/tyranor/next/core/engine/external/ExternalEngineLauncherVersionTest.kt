package com.tyranor.next.core.engine.external

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalEngineLauncherVersionTest {
    @Test
    fun n2SystemAcceptsTheFirstPublishedHost() {
        assertEquals(
            ExternalEngineErrorCode.PACKAGE_OUTDATED,
            ExternalEngineLauncher.versionCodeError(0L, N2SystemExternalEngineModule),
        )
        assertNull(ExternalEngineLauncher.versionCodeError(1L, N2SystemExternalEngineModule))
    }

    @Test
    fun ai5WinRequiresTheHostWithFixedAssetNameAndPermissionPrompt() {
        assertEquals(
            ExternalEngineErrorCode.PACKAGE_OUTDATED,
            ExternalEngineLauncher.versionCodeError(2L, Ai5ExternalEngineModule),
        )
        assertNull(ExternalEngineLauncher.versionCodeError(3L, Ai5ExternalEngineModule))
        assertNull(ExternalEngineLauncher.versionCodeError(4L, Ai5ExternalEngineModule))
    }

    @Test
    fun ai5WinRejectsUnofficialPublisherSeparatelyFromVersion() {
        val target = ExternalModuleTarget(Ai5ExternalEngineModule)
        val official = ExternalEngineLauncher.InstalledPackage(
            3, "0.1.2", Ai5HostContract.PUBLISHER_CERT_SHA256,
        )
        assertNull(ExternalEngineLauncher.checkInstallation(target) { official })

        val spoofed = ExternalEngineLauncher.InstalledPackage(3, "0.1.2", setOf("00".repeat(32)))
        val mismatch = ExternalEngineLauncher.checkInstallation(target) { spoofed }
        assertEquals(ExternalEngineErrorCode.PACKAGE_PUBLISHER_MISMATCH, mismatch?.error)
        assertEquals(target, mismatch?.installTarget)

        // 未声明发布者约束的模块保持既有按包名与版本判定。
        assertNull(
            ExternalEngineLauncher.checkInstallation(ExternalModuleTarget(RenPyExternalEngineModule)) {
                ExternalEngineLauncher.InstalledPackage(10100, "1.0", emptySet())
            },
        )
    }

    @Test
    fun samePackageVersionsAreNotInterchangeable() {
        assertNull(ExternalEngineLauncher.versionCodeError(10100L, RenPyExternalEngineModule))
        assertEquals(
            ExternalEngineErrorCode.PACKAGE_VERSION_MISMATCH,
            ExternalEngineLauncher.versionCodeError(10200L, RenPyExternalEngineModule),
        )
        assertEquals(
            ExternalEngineErrorCode.PACKAGE_OUTDATED,
            ExternalEngineLauncher.versionCodeError(10100L, RenPy853ExternalEngineModule),
        )
        assertNull(ExternalEngineLauncher.versionCodeError(10200L, RenPy853ExternalEngineModule))
    }

    @Test
    fun oldModuleVersionRangeIncludesBothBoundaries() {
        assertEquals(
            ExternalEngineErrorCode.PACKAGE_OUTDATED,
            ExternalEngineLauncher.versionCodeError(10099L, RenPyExternalEngineModule),
        )
        assertNull(ExternalEngineLauncher.versionCodeError(10199L, RenPyExternalEngineModule))
        assertNull(ExternalEngineLauncher.versionCodeError(0L, RenPy77ExternalEngineModule))
        assertNull(ExternalEngineLauncher.versionCodeError(Long.MAX_VALUE, RenPy77ExternalEngineModule))
    }

    @Test
    fun acceptsOnlyInstalledVersionsAtOrAboveModuleMinimum() {
        assertFalse(ExternalEngineLauncher.isVersionCodeSupported(10_199L, 10_200L))
        assertTrue(ExternalEngineLauncher.isVersionCodeSupported(10_200L, 10_200L))
        assertTrue(ExternalEngineLauncher.isVersionCodeSupported(10_201L, 10_200L))
    }

    @Test
    fun zeroMinimumPreservesAnyInstalledVersionCompatibility() {
        assertTrue(ExternalEngineLauncher.isVersionCodeSupported(1L, 0L))
        assertTrue(ExternalEngineLauncher.isVersionCodeSupported(0L, 0L))
    }

    @Test
    fun anOlderHostIsOutdatedOnlyForTheTargetsThatNeedANewerOne() {
        val windows = "mo6tw-pc-zhs"
        val ps3 = "mo6tw"

        assertEquals(
            ExternalEngineErrorCode.PACKAGE_OUTDATED,
            ExternalEngineLauncher.versionCodeError(3L, ImpactoExternalEngineModule, windows),
        )
        assertNull(ExternalEngineLauncher.versionCodeError(4L, ImpactoExternalEngineModule, windows))
        assertNull(ExternalEngineLauncher.versionCodeError(5L, ImpactoExternalEngineModule, windows))
        // The same installed host still launches the profiles that existed before the patch series.
        assertNull(ExternalEngineLauncher.versionCodeError(3L, ImpactoExternalEngineModule, ps3))
        // Without a target only the module-wide minimum applies (engine page install state).
        assertNull(ExternalEngineLauncher.versionCodeError(3L, ImpactoExternalEngineModule))
        assertEquals(
            ExternalEngineErrorCode.PACKAGE_OUTDATED,
            ExternalEngineLauncher.versionCodeError(2L, ImpactoExternalEngineModule),
        )
    }

    @Test
    fun modulesWithoutPerTargetRulesIgnoreTheTargetWhenCheckingTheirMinimumVersion() {
        assertEquals(10100L, RenPyExternalEngineModule.minimumVersionCodeFor("DIR"))
        assertEquals(10200L, RenPy853ExternalEngineModule.minimumVersionCodeFor("DIR"))
        // The previous results do not change when a target is passed.
        assertNull(ExternalEngineLauncher.versionCodeError(10100L, RenPyExternalEngineModule, "DIR"))
        assertEquals(
            ExternalEngineErrorCode.PACKAGE_OUTDATED,
            ExternalEngineLauncher.versionCodeError(10100L, RenPy853ExternalEngineModule, "DIR"),
        )
    }
}
