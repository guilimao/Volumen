package dev.volumen.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ReleaseSignatureVerifierTest {
    private val verifier = ReleaseSignatureVerifier()

    @Test
    fun `verifies the real yt-dlp release signature`() {
        val sha = verifier.verifyAndReadChecksum(
            resource("yt-dlp-public.key"),
                resourceBytes("SHA2-256SUMS"),
                resourceBytes("SHA2-256SUMS.sig"),
                publishedAtEpochMs = 1797121004000L,
            )
        assertEquals("64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf", sha)
    }

    @Test
    fun `rejects a tampered checksum manifest`() {
        val changed = resourceBytes("SHA2-256SUMS").also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(SecurityException::class.java) {
            verifier.verifyAndReadChecksum(resource("yt-dlp-public.key"), changed, resourceBytes("SHA2-256SUMS.sig"))
        }
    }

    @Test
    fun `rejects a digest mismatch with GitHub metadata`() {
        assertThrows(SecurityException::class.java) {
            verifier.verifyAndReadChecksum(
                resource("yt-dlp-public.key"),
                resourceBytes("SHA2-256SUMS"),
                resourceBytes("SHA2-256SUMS.sig"),
                githubDigest = "0".repeat(64),
            )
        }
    }

    @Test
    fun `rejects duplicate checksum entries`() {
        val manifest = "${resource("SHA2-256SUMS")}\n${resource("SHA2-256SUMS").lineSequence().first()}\n"
        assertThrows(SecurityException::class.java) { ReleaseChecksumParser.parse(manifest) }
    }

    private fun resource(name: String): String = resourceBytes(name).toString(Charsets.UTF_8)

    private fun resourceBytes(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/$name")).use { it.readBytes() }
}
