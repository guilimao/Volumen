package dev.volumen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `overlong components are rejected instead of overflowing`() {
        assertNull(RuntimeVersion.parseOrNull("2026.12.12.1234567890"))
        assertNull(RuntimeVersion.parseOrNull("2026.12.12.12345678901234567890"))
        assertFalse(runCatching { RuntimeVersion("2026.12.12.1234567890") }.isSuccess)
    }

    @Test
    fun `nine digit components compare numerically without throwing`() {
        assertTrue(RuntimeVersion("2026.12.12.999999999") > RuntimeVersion("2026.12.12"))
        assertTrue(RuntimeVersion("2026.12.12.1") < RuntimeVersion("2026.12.12.999999999"))
        assertEquals(0, RuntimeVersion("2026.12.12.000000001").compareTo(RuntimeVersion("2026.12.12.1")))
    }
}
