package com.tyranor.next.ui.engine

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.EasyRpgExternalEngineModule
import com.tyranor.next.core.engine.external.ExternalEngineLauncher
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.core.net.testHttpRoundTrip
import com.tyranor.next.theme.TyranorNextTheme
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** 拦截长按卸载发出的 ACTION_DELETE，不实际卸载隔离包外已安装的 EasyRPG 宿主。 */
class ExternalModuleUninstallDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before
    fun requireFixture() {
        assumeTrue(context.packageName == "com.tyranor.next.ethornelltest")
        assumeTrue(InstrumentationRegistry.getArguments().getString("external_module_uninstall_test") == "true")
        assumeTrue(ExternalEngineLauncher.checkInstallation(context, EasyRpgExternalEngineModule) == null)
    }

    @Test
    fun longPressInstalledEasyRpgDialogEntryRequestsSystemUninstall() {
        val intents = LinkedBlockingQueue<Intent>()
        val monitor = uninstallMonitor(intents)
        instrumentation.addMonitor(monitor)
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(404, null) }
        try {
            compose.setContent { TyranorNextTheme { EngineScreen(isSelected = true) } }
            val easyRpg = context.getString(R.string.external_easyrpg_module_name)
            val installed = context.getString(R.string.engine_module_installed)
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(easyRpg))
            compose.onNodeWithText(easyRpg).performClick()

            val dialogEntry = hasText(easyRpg) and hasAnyAncestor(isDialog())
            compose.waitUntil(10_000) {
                compose.onAllNodes(dialogEntry and hasText(installed)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(dialogEntry and hasText(installed)).assertIsDisplayed()
            compose.onNode(dialogEntry).performTouchInput { longClick() }

            val sent = requireNotNull(intents.poll(5, TimeUnit.SECONDS))
            assertEquals(Intent.ACTION_DELETE, sent.action)
            assertEquals("package:${EasyRpgExternalEngineModule.packageName}", sent.dataString)
            assertTrue(sent.getBooleanExtra(Intent.EXTRA_RETURN_RESULT, false))

            compose.waitForIdle()
            compose.onNode(dialogEntry and hasText(installed)).assertIsDisplayed()
            assertNull(ExternalEngineLauncher.checkInstallation(context, EasyRpgExternalEngineModule))
            assertNull(
                "A single long press must launch exactly one uninstall request",
                intents.poll(1, TimeUnit.SECONDS),
            )
        } finally {
            testHttpRoundTrip = null
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun longPressBuiltInDialogEntryDoesNotRequestUninstall() {
        val intents = LinkedBlockingQueue<Intent>()
        val monitor = uninstallMonitor(intents)
        instrumentation.addMonitor(monitor)
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(404, null) }
        try {
            compose.setContent { TyranorNextTheme { EngineScreen(isSelected = true) } }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Tyrano"))
            compose.onNodeWithText("Tyrano").performClick()

            val dialogEntry = hasText("Tyranor-2.3.4") and hasAnyAncestor(isDialog())
            compose.waitUntil(10_000) {
                compose.onAllNodes(dialogEntry).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(dialogEntry).assertIsDisplayed()
            compose.onNode(dialogEntry).performTouchInput { longClick() }

            compose.waitForIdle()
            assertNull(intents.poll(1, TimeUnit.SECONDS))
            assertNull(ExternalEngineLauncher.checkInstallation(context, EasyRpgExternalEngineModule))
        } finally {
            testHttpRoundTrip = null
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun uninstallMonitor(intents: LinkedBlockingQueue<Intent>) = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_DELETE) return null
            intents.add(intent)
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
    }
}
