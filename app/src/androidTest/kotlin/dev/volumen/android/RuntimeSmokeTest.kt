package dev.volumen.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.android.update.RuntimeUpdateEntryPoint
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuntimeSmokeTest {
    @Test
    fun installsBundledRuntimeAndExecutesNativeHelpers() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, RuntimeUpdateEntryPoint::class.java)
        val installed = withTimeout(60_000) { entryPoint.runtimeManager().ensureInstalled() }
        val probe = withTimeout(60_000) { entryPoint.runtimeProbe().probe(installed.archive, installed.version) }

        assertEquals(installed.version, probe.version)
        assertTrue(probe.ejsVersion?.isNotBlank() == true)
        assertTrue(probe.quickJsAvailable)
        assertTrue(probe.ffmpegAvailable)
        assertTrue(probe.galleryDlAvailable)
        assertTrue(probe.galleryDlVersion?.isNotBlank() == true)
    }
}
