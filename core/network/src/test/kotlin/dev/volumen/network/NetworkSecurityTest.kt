package dev.volumen.network

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NetworkSecurityTest {
    @Test
    fun `dns rejects untrusted hosts before resolving`() {
        var calls = 0
        val delegate = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                calls++
                return listOf(InetAddress.getLoopbackAddress())
            }
        }
        val dns = TrustedHostDns(delegate)
        val trusted = listOf(
            "api.github.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "pypi.org",
            "files.pythonhosted.org",
        )
        for (host in trusted) {
            assertEquals(1, dns.lookup(host).size)
        }
        assertEquals(trusted.size, calls)
        assertThrows(UnknownHostException::class.java) { dns.lookup("example.com") }
        assertThrows(UnknownHostException::class.java) {
            dns.lookup("github.com.evil.example")
        }
        assertEquals(trusted.size, calls)
    }

    @Test
    fun `bounded metadata reader enforces the byte limit`() {
        assertEquals(
            "abcdef",
            readUtf8Limited(ByteArrayInputStream("abcdef".toByteArray()), declaredLength = -1, maxBytes = 6),
        )
        assertThrows(IOException::class.java) {
            readUtf8Limited(ByteArrayInputStream("abcdef".toByteArray()), declaredLength = -1, maxBytes = 5)
        }
        assertThrows(IOException::class.java) {
            readUtf8Limited(ByteArrayInputStream("abc".toByteArray()), declaredLength = 10, maxBytes = 5)
        }
    }
}
