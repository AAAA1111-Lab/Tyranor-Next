package com.tyranor.next.ui.engine

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.ExternalEngineLauncher
import com.tyranor.next.core.engine.external.Godot3ExternalEngineModule
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.theme.TyranorNextTheme
import com.tyranor.next.ui.common.LaunchErrorDialog
import com.tyranor.next.ui.common.toErrorState
import com.tyranor.next.ui.game.GameActionsSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** 在隔离包检查两个获取入口的实际 Intent，拦截外跳，避免设备开始下载。 */
class ExternalModuleEntryDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val game = ScanGame("Godot fixture", "file:///missing/game.pck", EngineType.GODOT3, "game.pck")

    @Before
    fun requireFixture() {
        assumeTrue(context.packageName == "com.tyranor.next.ethornelltest")
        assumeTrue(InstrumentationRegistry.getArguments().getString("external_module_test") == "true")
        assumeTrue(ExternalEngineLauncher.checkInstallation(context, Godot3ExternalEngineModule) != null)
    }

    @Test
    fun missingModuleInGameSheetOpensItsOwnApk() {
        compose.setContent {
            TyranorNextTheme {
                GameActionsSheet(game, onDismiss = {}, onGameUpdated = {}, onEngineSettings = {})
            }
        }
        assertGodotLink()
    }

    @Test
    fun launchFailureRetainsTheGameTargetAndOpensTheSameApk() {
        val failure = requireNotNull(
            ExternalEngineLauncher.checkInstallation(context, Godot3ExternalEngineModule, game.launchTarget),
        )
        assertEquals(game.launchTarget, failure.installTarget?.launchTarget)
        val state = requireNotNull(LaunchResult.Failure.ExternalModuleFailed(failure).toErrorState(context))
        compose.setContent { TyranorNextTheme { LaunchErrorDialog(state) {} } }
        assertGodotLink()
    }

    private fun assertGodotLink() {
        val intents = LinkedBlockingQueue<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                intents.add(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            val button = context.getString(R.string.engine_module_download)
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(button).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(button).performClick()
            val sent = requireNotNull(intents.poll(5, TimeUnit.SECONDS))
            assertEquals(Godot3ExternalEngineModule.installUrl, sent.dataString)
            assertTrue(sent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
