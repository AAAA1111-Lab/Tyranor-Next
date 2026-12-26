package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.external.ExternalEngineLauncher.InstalledPackage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalModuleStatusTest {
    @Test
    fun n2SystemKeepsItsInstallTargetAndChecksUpdatesOnlyAfterInstallation() = runBlocking {
        // 本地 JVM 的 SDK_INT 为 0，在模块边界模拟 Android 11。
        val module = object : ExternalEngineModule by N2SystemExternalEngineModule {
            override fun unsupportedSystemMessage(sdk: Int) = N2SystemExternalEngineModule.unsupportedSystemMessage(30)
        }
        val target = ExternalModuleTarget(module, "game-dir")
        val missing = externalModuleStatuses(
            listOf(target),
            lookup = { assertEquals("com.tyranor.next.n2system", it); null },
            check = { _, _ -> error("uninstalled host must not check for updates") },
        ).toList().single().getValue(module.id)
        assertTrue(missing.canInstall)
        assertEquals(target, missing.failure?.installTarget)

        val snapshots = externalModuleStatuses(
            listOf(target),
            lookup = { InstalledPackage(1, "0.1.0") },
            check = { source, installed ->
                assertEquals(N2SystemExternalEngineModule.distribution.source, source)
                ExternalEngineUpdate(installed, "0.2.0")
            },
        ).toList().map { it.getValue(module.id) }
        assertTrue(snapshots.first().ready)
        assertNull(snapshots.first().update)
        assertEquals(ExternalEngineUpdate("0.1.0", "0.2.0"), snapshots.last().update)
        assertTrue(snapshots.last().ready)
    }

    @Test
    fun ai5WinKeepsInstallTargetAndChecksUpdatesOnlyAfterInstallation() = runBlocking {
        val target = ExternalModuleTarget(Ai5ExternalEngineModule, "yuno")
        val missing = externalModuleStatuses(
            listOf(target),
            lookup = { assertEquals("com.tyranor.next.ai5", it); null },
            check = { _, _ -> error("uninstalled host must not check for updates") },
        ).toList().single().getValue(Ai5ExternalEngineModule.id)
        assertTrue(missing.canInstall)
        assertEquals(target, missing.failure?.installTarget)

        val snapshots = externalModuleStatuses(
            listOf(target),
            lookup = { InstalledPackage(3, "0.1.2", Ai5HostContract.PUBLISHER_CERT_SHA256) },
            check = { source, installed ->
                assertEquals(Ai5ExternalEngineModule.distribution.source, source)
                ExternalEngineUpdate(installed, "0.1.3")
            },
        ).toList().map { it.getValue(Ai5ExternalEngineModule.id) }
        assertTrue(snapshots.first().ready)
        assertNull(snapshots.first().update)
        assertEquals(ExternalEngineUpdate("0.1.2", "0.1.3"), snapshots.last().update)
        assertTrue(snapshots.last().ready)

        val spoofed = externalModuleStatuses(
            listOf(target),
            lookup = { InstalledPackage(3, "0.1.2", setOf("00".repeat(32))) },
            check = { _, _ -> null },
        ).toList().single().getValue(Ai5ExternalEngineModule.id)
        assertEquals(ExternalEngineErrorCode.PACKAGE_PUBLISHER_MISMATCH, spoofed.failure?.error)
        assertTrue(spoofed.canInstall)
    }

    @Test
    fun qlieRequiresOfficialPublisherCertificateAndChecksUpdatesAfterInstallation() = runBlocking {
        val target = ExternalModuleTarget(QlieExternalEngineModule)
        val missing = externalModuleStatuses(
            listOf(target),
            lookup = { assertEquals("com.tyranor.next.qlie", it); null },
            check = { _, _ -> error("uninstalled host must not check for updates") },
        ).toList().single().getValue(QlieExternalEngineModule.id)
        assertTrue(missing.canInstall)
        assertEquals(target, missing.failure?.installTarget)

        val snapshots = externalModuleStatuses(
            listOf(target),
            lookup = { InstalledPackage(1, "0.1.0", QlieHostContract.PUBLISHER_CERT_SHA256) },
            check = { source, installed ->
                assertEquals(QlieExternalEngineModule.distribution.source, source)
                ExternalEngineUpdate(installed, "0.2.0")
            },
        ).toList().map { it.getValue(QlieExternalEngineModule.id) }
        assertTrue(snapshots.first().ready)
        assertNull(snapshots.first().update)
        assertEquals(ExternalEngineUpdate("0.1.0", "0.2.0"), snapshots.last().update)
        assertTrue(snapshots.last().ready)

        val spoofed = externalModuleStatuses(
            listOf(target),
            lookup = { InstalledPackage(1, "0.1.0", setOf("00".repeat(32))) },
            check = { _, _ -> null },
        ).toList().single().getValue(QlieExternalEngineModule.id)
        assertEquals(ExternalEngineErrorCode.PACKAGE_PUBLISHER_MISMATCH, spoofed.failure?.error)
        assertTrue(spoofed.canInstall)
    }

    @Test
    fun samePackageHasOneLookupButSeparateVersionDecisionsEvenWhenMissing() = runBlocking {
        val old = ExternalModuleTarget(RenPyExternalEngineModule)
        val current = ExternalModuleTarget(RenPy853ExternalEngineModule)
        for (installed in listOf(null, InstalledPackage(10200, "1.02.00"))) {
            var reads = 0
            val statuses = externalModuleStatuses(
                listOf(old, current),
                lookup = { reads++; installed },
                check = { _, _ -> error("fixed link cannot check for releases") },
            ).toList().single()
            assertEquals(1, reads)
            val oldStatus = statuses.getValue(old.module.id)
            assertEquals(old, oldStatus.failure?.installTarget)
            assertEquals(
                if (installed == null) ExternalEngineErrorCode.PACKAGE_NOT_INSTALLED
                else ExternalEngineErrorCode.PACKAGE_VERSION_MISMATCH,
                oldStatus.failure?.error,
            )
            assertEquals(installed != null, statuses.getValue(current.module.id).ready)
        }
    }

    @Test
    fun targetFailureSurvivesAnOptionalUpdateAndMissingPackagesDoNotQuery() = runBlocking {
        val target = ExternalModuleTarget(ImpactoExternalEngineModule, "sg-pc")
        val missing = ExternalModuleTarget(EasyRpgExternalEngineModule)
        val snapshots = externalModuleStatuses(
            listOf(target, missing),
            lookup = { if (it == target.module.packageName) InstalledPackage(4, "0.2.0") else null },
            check = { source, installed ->
                assertEquals(target.module.updateSource, source)
                ExternalEngineUpdate(installed, "0.4.0")
            },
        ).toList()
        assertEquals(2, snapshots.size)
        assertNull(snapshots.first().getValue(target.module.id).update)
        val latest = snapshots.last().getValue(target.module.id)
        assertEquals(ExternalEngineErrorCode.PACKAGE_OUTDATED, latest.failure?.error)
        assertEquals(target, latest.failure?.installTarget)
        assertEquals("0.4.0", latest.update?.latestVersion)
        assertTrue(snapshots.last().getValue(missing.module.id).canInstall)
        assertNull(ExternalEngineLauncher.checkInstallation(target.copy(launchTarget = "mo6tw")) {
            InstalledPackage(4, "0.2.0")
        })
    }

    @Test
    fun fastSourcePublishesBeforeSlowOneAndCancellationStopsPublishing() = runBlocking {
        val slow = ExternalModuleTarget(ImpactoExternalEngineModule)
        val fast = ExternalModuleTarget(EasyRpgExternalEngineModule)
        val started = CompletableDeferred<Unit>()
        val published = CompletableDeferred<Unit>()
        val snapshots = mutableListOf<Map<String, ExternalModuleStatus>>()
        val job = launch {
            externalModuleStatuses(
                listOf(slow, fast),
                lookup = { InstalledPackage(1, "0.1.0") },
                check = { source, installed ->
                    if (source == slow.module.updateSource) {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                    started.await()
                    ExternalEngineUpdate(installed, "0.4.0")
                },
            ).collect {
                snapshots.add(it)
                if (it.getValue(fast.module.id).update != null) published.complete(Unit)
            }
        }
        withTimeout(5_000) { published.await() }
        job.cancelAndJoin()
        assertEquals(2, snapshots.size)
        assertNull(snapshots.last().getValue(slow.module.id).update)
        val fresh = externalModuleStatuses(
            listOf(fast),
            lookup = { InstalledPackage(1002, "0.4.0") },
            check = { _, _ -> null },
        ).first()
        assertNull(fresh.getValue(fast.module.id).update)
    }

    @Test
    fun missingPackageHasNoInstalledSnapshotAndCannotUninstall() = runBlocking {
        val target = ExternalModuleTarget(EasyRpgExternalEngineModule)
        val status = externalModuleStatuses(
            listOf(target),
            lookup = { assertEquals(EasyRpgExternalEngineModule.packageName, it); null },
            check = { _, _ -> error("uninstalled host must not check for updates") },
        ).toList().single().getValue(EasyRpgExternalEngineModule.id)
        assertEquals(ExternalEngineErrorCode.PACKAGE_NOT_INSTALLED, status.failure?.error)
        assertNull(status.installed)
        assertFalse(status.canUninstall)
        assertTrue(status.canInstall)
    }

    @Test
    fun installedModuleKeepsSnapshotAndUninstallabilityAcrossUpdate() = runBlocking {
        val target = ExternalModuleTarget(YurisExternalEngineModule, "game-dir")
        val installed = InstalledPackage(13, "0.2.0")
        val snapshots = externalModuleStatuses(
            listOf(target),
            lookup = { installed },
            check = { source, version ->
                assertEquals(YurisExternalEngineModule.updateSource, source)
                assertEquals("0.2.0", version)
                ExternalEngineUpdate(version, "0.4.0")
            },
        ).toList()
        val local = snapshots.first().getValue(YurisExternalEngineModule.id)
        assertTrue(local.ready)
        assertNull(local.update)
        assertEquals(installed, local.installed)
        assertEquals(13L, local.installed?.code ?: -1L)
        assertEquals("0.2.0", local.installed?.versionName)
        assertTrue(local.canUninstall)
        val updated = snapshots.last().getValue(YurisExternalEngineModule.id)
        assertEquals(ExternalEngineUpdate("0.2.0", "0.4.0"), updated.update)
        assertTrue(updated.ready)
        assertEquals(installed, updated.installed)
        assertTrue(updated.canUninstall)

        val easyRpgTarget = ExternalModuleTarget(EasyRpgExternalEngineModule)
        val easyRpgInstalled = InstalledPackage(EasyRpgExternalEngineModule.minimumVersionCode, "1.0")
        val easyRpg = externalModuleStatuses(
            listOf(easyRpgTarget),
            lookup = { easyRpgInstalled },
            check = { _, _ -> null },
        ).toList().single().getValue(EasyRpgExternalEngineModule.id)
        assertTrue(easyRpg.ready)
        assertEquals(easyRpgInstalled, easyRpg.installed)
        assertTrue(easyRpg.canUninstall)
    }

    @Test
    fun singleModulePackageOutdatedInstallRemainsUninstallable() = runBlocking {
        val target = ExternalModuleTarget(YurisExternalEngineModule)
        val installed = InstalledPackage(6, "0.1.0")
        val status = externalModuleStatuses(
            listOf(target),
            lookup = { installed },
            check = { _, _ -> null },
        ).toList().single().getValue(YurisExternalEngineModule.id)
        assertEquals(ExternalEngineErrorCode.PACKAGE_OUTDATED, status.failure?.error)
        assertFalse(status.ready)
        assertEquals(installed, status.installed)
        assertTrue(status.canUninstall)
    }

    @Test
    fun renPySharedPackageUninstallFollowsInstalledVersionRange() = runBlocking {
        val sharedPackage = RenPyExternalEngineModule.packageName
        val targets = listOf(
            ExternalModuleTarget(RenPyExternalEngineModule),
            ExternalModuleTarget(RenPy853ExternalEngineModule),
            ExternalModuleTarget(RenPy77ExternalEngineModule),
            ExternalModuleTarget(RenPy86ExternalEngineModule),
        )
        val expectations = listOf(
            Pair(
                10100L,
                RenPyExpectation(
                    ready850 = true,
                    error850 = null,
                    uninstall850 = true,
                    ready853 = false,
                    error853 = ExternalEngineErrorCode.PACKAGE_OUTDATED,
                    uninstall853 = false,
                ),
            ),
            Pair(
                10199L,
                RenPyExpectation(
                    ready850 = true,
                    error850 = null,
                    uninstall850 = true,
                    ready853 = false,
                    error853 = ExternalEngineErrorCode.PACKAGE_OUTDATED,
                    uninstall853 = false,
                ),
            ),
            Pair(
                10200L,
                RenPyExpectation(
                    ready850 = false,
                    error850 = ExternalEngineErrorCode.PACKAGE_VERSION_MISMATCH,
                    uninstall850 = false,
                    ready853 = true,
                    error853 = null,
                    uninstall853 = true,
                ),
            ),
            Pair(
                10000L,
                RenPyExpectation(
                    ready850 = false,
                    error850 = ExternalEngineErrorCode.PACKAGE_OUTDATED,
                    uninstall850 = false,
                    ready853 = false,
                    error853 = ExternalEngineErrorCode.PACKAGE_OUTDATED,
                    uninstall853 = false,
                ),
            ),
        )
        for ((code, expected) in expectations) {
            val reads = mutableMapOf<String, Int>()
            val statuses = externalModuleStatuses(
                targets,
                lookup = { name ->
                    reads[name] = (reads[name] ?: 0) + 1
                    when (name) {
                        sharedPackage -> InstalledPackage(code, "8.5")
                        RenPy77ExternalEngineModule.packageName -> InstalledPackage(1, "7.7.1")
                        RenPy86ExternalEngineModule.packageName ->
                            InstalledPackage(RenPy86ExternalEngineModule.minimumVersionCode, "8.6.0")
                        else -> null
                    }
                },
                check = { _, _ -> null },
            ).toList().single()
            assertEquals(1, reads[sharedPackage])
            assertEquals(1, reads[RenPy77ExternalEngineModule.packageName])
            assertEquals(1, reads[RenPy86ExternalEngineModule.packageName])

            val status850 = statuses.getValue(RenPyExternalEngineModule.id)
            val status853 = statuses.getValue(RenPy853ExternalEngineModule.id)
            val sharedInstalled = InstalledPackage(code, "8.5")
            assertEquals(sharedInstalled, status850.installed)
            assertEquals(sharedInstalled, status853.installed)
            assertEquals(expected.ready850, status850.ready)
            assertEquals(expected.error850, status850.failure?.error)
            assertEquals(expected.uninstall850, status850.canUninstall)
            assertEquals(expected.ready853, status853.ready)
            assertEquals(expected.error853, status853.failure?.error)
            assertEquals(expected.uninstall853, status853.canUninstall)

            val status77 = statuses.getValue(RenPy77ExternalEngineModule.id)
            assertEquals(InstalledPackage(1, "7.7.1"), status77.installed)
            assertTrue(status77.ready)
            assertTrue(status77.canUninstall)
            val status86 = statuses.getValue(RenPy86ExternalEngineModule.id)
            assertEquals(
                InstalledPackage(RenPy86ExternalEngineModule.minimumVersionCode, "8.6.0"),
                status86.installed,
            )
            assertTrue(status86.ready)
            assertTrue(status86.canUninstall)
        }
    }

    @Test
    fun unsupportedSystemStillPreReadsPackageButCannotUninstall() = runBlocking {
        val module = n2SystemOnSdk(29)
        val target = ExternalModuleTarget(module)
        val installed = InstalledPackage(2, "0.2.0")
        var reads = 0
        val status = externalModuleStatuses(
            listOf(target),
            lookup = {
                assertEquals(N2SystemExternalEngineModule.packageName, it)
                reads++
                installed
            },
            check = { _, _ -> error("unsupported host must not check for updates") },
        ).toList().single().getValue(module.id)
        assertEquals(1, reads)
        assertEquals(ExternalEngineErrorCode.PREPARE_FAILED, status.failure?.error)
        assertEquals(N2SystemExternalEngineModule.unsupportedSystemMessage(29), status.failure?.messageRes)
        assertEquals(installed, status.installed)
        assertFalse(status.ready)
        assertFalse(status.canUninstall)
    }

    @Test
    fun supportedSystemWrapperKeepsSnapshotAndAllowsUninstall() = runBlocking {
        val module = n2SystemOnSdk(30)
        val target = ExternalModuleTarget(module)
        val installed = InstalledPackage(2, "0.2.0")
        var reads = 0
        val snapshots = externalModuleStatuses(
            listOf(target),
            lookup = { reads++; installed },
            check = { _, version ->
                assertEquals("0.2.0", version)
                ExternalEngineUpdate(version, "0.3.0")
            },
        ).toList()
        assertEquals(1, reads)
        val local = snapshots.first().getValue(module.id)
        assertTrue(local.ready)
        assertNull(local.update)
        assertEquals(installed, local.installed)
        assertTrue(local.canUninstall)
        val updated = snapshots.last().getValue(module.id)
        assertEquals(ExternalEngineUpdate("0.2.0", "0.3.0"), updated.update)
        assertEquals(installed, updated.installed)
        assertTrue(updated.canUninstall)
    }

    @Test
    fun preReadCachesEachDistinctPackageOnceWhenMissing() = runBlocking {
        val targets = listOf(
            ExternalModuleTarget(RenPyExternalEngineModule),
            ExternalModuleTarget(RenPy853ExternalEngineModule),
            ExternalModuleTarget(EasyRpgExternalEngineModule),
        )
        val reads = mutableMapOf<String, Int>()
        val statuses = externalModuleStatuses(
            targets,
            lookup = {
                reads[it] = (reads[it] ?: 0) + 1
                null
            },
            check = { _, _ -> error("missing packages must not check for updates") },
        ).toList().single()
        assertEquals(
            mapOf(
                RenPyExternalEngineModule.packageName to 1,
                EasyRpgExternalEngineModule.packageName to 1,
            ),
            reads,
        )
        assertEquals(3, statuses.size)
        assertTrue(statuses.values.all { it.installed == null && !it.canUninstall })
    }

    private fun n2SystemOnSdk(simulatedSdk: Int): ExternalEngineModule =
        object : ExternalEngineModule by N2SystemExternalEngineModule {
            override fun unsupportedSystemMessage(sdk: Int) =
                N2SystemExternalEngineModule.unsupportedSystemMessage(simulatedSdk)
        }

    private data class RenPyExpectation(
        val ready850: Boolean,
        val error850: ExternalEngineErrorCode?,
        val uninstall850: Boolean,
        val ready853: Boolean,
        val error853: ExternalEngineErrorCode?,
        val uninstall853: Boolean,
    )
}
