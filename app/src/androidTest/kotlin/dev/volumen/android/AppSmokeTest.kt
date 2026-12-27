package dev.volumen.android

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun showsMainNavigation() {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("Volumen").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Volumen").assertExists()
        compose.onNodeWithText("下载").assertExists()
        compose.onNodeWithText("媒体库").assertExists()
        compose.onNodeWithText("设置").assertExists()
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun grantNotificationPermission() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val permissions = buildList {
                add(Manifest.permission.POST_NOTIFICATIONS)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.READ_MEDIA_IMAGES)
                    add(Manifest.permission.READ_MEDIA_VIDEO)
                    add(Manifest.permission.READ_MEDIA_AUDIO)
                } else {
                    add(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
            }
            permissions.forEach { permission ->
                instrumentation.uiAutomation.executeShellCommand(
                    "pm grant ${instrumentation.targetContext.packageName} $permission",
                ).close()
            }
        }
    }
}
