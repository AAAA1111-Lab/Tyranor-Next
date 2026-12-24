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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalModuleStatusTest {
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
}
