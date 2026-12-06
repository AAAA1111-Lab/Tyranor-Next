package com.tyranor.next.ui.common

import android.content.res.Configuration
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.MainActivity
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.core.settings.AppearanceStyle
import com.tyranor.next.theme.AppThemeColors
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainSystemBarsDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun darkThemeKeepsLightStatusBarIconsAfterConfigurationChange() {
        MotionDeviceAcceptance.require(enhanced = null)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val originalStyle = AppSettingsStore.getAppearanceStyle(context)
        val originalMode = AppSettingsStore.getThemeMode(context)

        fun setTheme(style: AppearanceStyle, mode: String) = instrumentation.runOnMainSync {
            AppSettingsStore.setAppearanceStyle(context, style)
            AppSettingsStore.setThemeMode(context, mode)
            AppThemeColors.refresh(context)
        }

        try {
            setTheme(AppearanceStyle.DEFAULT, AppSettingsStore.THEME_MODE_LIGHT)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitStatusBarAppearance(scenario, darkIcons = true, stage = "Initial light theme")
                setTheme(AppearanceStyle.DEFAULT, AppSettingsStore.THEME_MODE_DARK)
                awaitStatusBarAppearance(scenario, darkIcons = false, stage = "Before configuration change")

                scenario.onActivity { activity ->
                    val changed = Configuration(activity.resources.configuration).apply {
                        val oldWidth = screenWidthDp
                        screenWidthDp = screenHeightDp
                        screenHeightDp = oldWidth
                        orientation = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                            Configuration.ORIENTATION_PORTRAIT
                        } else {
                            Configuration.ORIENTATION_LANDSCAPE
                        }
                    }
                    activity.window.decorView.dispatchConfigurationChanged(changed)
                }

                awaitStatusBarAppearance(scenario, darkIcons = false, stage = "After configuration change")
            }
        } finally {
            setTheme(originalStyle, originalMode)
        }
    }

    private fun awaitStatusBarAppearance(
        scenario: ActivityScenario<MainActivity>,
        darkIcons: Boolean,
        stage: String,
    ) {
        compose.waitUntil(conditionDescription = "$stage uses the expected status bar icons", timeoutMillis = 5_000) {
            var matches = false
            scenario.onActivity { activity ->
                val window = activity.window
                matches = WindowCompat.getInsetsController(window, window.decorView)
                    .isAppearanceLightStatusBars == darkIcons
            }
            matches
        }
    }
}
