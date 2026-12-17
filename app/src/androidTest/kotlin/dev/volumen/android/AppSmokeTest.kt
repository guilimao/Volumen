package dev.volumen.android

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun showsMainNavigation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${instrumentation.targetContext.packageName} android.permission.POST_NOTIFICATIONS",
        ).close()
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithText("Volumen").assertExists()
            compose.onNodeWithText("下载").assertExists()
            compose.onNodeWithText("媒体库").assertExists()
            compose.onNodeWithText("设置").assertExists()
        }
    }
}
