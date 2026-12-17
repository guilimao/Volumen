package dev.volumen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeVersionTest {
    @Test
    fun `versions are compared numerically rather than lexicographically`() {
        assertTrue(RuntimeVersion("2026.12.12") > RuntimeVersion("2026.9.9"))
        assertTrue(RuntimeVersion("2026.10.2") > RuntimeVersion("2026.10.1"))
    }

    @Test
    fun `patch versions are supported`() {
        assertTrue(RuntimeVersion("2026.12.12.1") > RuntimeVersion("2026.12.12"))
        assertEquals(0, RuntimeVersion("2026.12.12.0").compareTo(RuntimeVersion("2026.12.12")))
    }

    @Test
    fun `unstable versions are rejected`() {
        assertNull(RuntimeVersion.parseOrNull("2026.12.12-dev"))
        assertNull(RuntimeVersion.parseOrNull("nightly"))
        assertNull(RuntimeVersion.parseOrNull(""))
    }
}
