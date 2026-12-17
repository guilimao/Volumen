package dev.volumen.network

import dev.volumen.model.RuntimeRelease
import java.io.ByteArrayInputStream
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureList
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.jcajce.JcaKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.jcajce.JcaPGPContentVerifierBuilderProvider

/** Verifies the detached release signature against the key pinned in the APK. */
@Singleton
class ReleaseSignatureVerifier @Inject constructor() {
    fun verifyAndReadChecksum(
        armoredPublicKey: String,
        signedChecksums: ByteArray,
        detachedSignature: ByteArray,
        githubDigest: String? = null,
        publishedAtEpochMs: Long? = null,
    ): String {
        require(signedChecksums.size <= MAX_CHECKSUM_BYTES) { "Checksum manifest is too large" }
        require(detachedSignature.size <= MAX_SIGNATURE_BYTES) { "Detached signature is too large" }
        val key = findPinnedKey(armoredPublicKey)
        val signatureBytes = PGPUtil.getDecoderStream(ByteArrayInputStream(detachedSignature))
        val factory = PGPObjectFactory(signatureBytes, JcaKeyFingerprintCalculator())
        var validSignature = false

        while (true) {
            val item = factory.nextObject() ?: break
            val signatures = when (item) {
                is PGPSignatureList -> item
                is PGPSignature -> listOf(item)
                else -> continue
            }
            for (signature in signatures) {
                if (signature.keyID != key.keyID) continue
                if (signature.hashAlgorithm !in SUPPORTED_HASHES) continue
                signature.init(JcaPGPContentVerifierBuilderProvider(), key)
                signature.update(signedChecksums)
                if (signature.verify()) {
                    validateSignatureTime(signature, publishedAtEpochMs)
                    validSignature = true
                }
            }
        }
        if (!validSignature) throw SecurityException("The yt-dlp release signature could not be verified")

        val sha256 = ReleaseChecksumParser.parse(signedChecksums.toString(Charsets.UTF_8))
        if (githubDigest != null && !githubDigest.equals(sha256, ignoreCase = true)) {
            throw SecurityException("GitHub digest does not match the signed checksum manifest")
        }
        return sha256
    }

    private fun findPinnedKey(armoredPublicKey: String): PGPPublicKey {
        val decoded = PGPUtil.getDecoderStream(ByteArrayInputStream(armoredPublicKey.toByteArray(Charsets.US_ASCII)))
        val rings = PGPPublicKeyRingCollection(decoded, JcaKeyFingerprintCalculator())
        val key = rings.flatMap { ring -> ring.toList() }
            .firstOrNull { it.fingerprint.joinToString("") { byte -> "%02X".format(byte) } == EXPECTED_FINGERPRINT }
            ?: throw SecurityException("The APK does not contain the expected yt-dlp signing key")
        val now = Instant.now()
        val createdAt = key.creationTime.toInstant()
        if (key.isRevoked || key.hasRevocation()) throw SecurityException("The yt-dlp signing key has been revoked")
        if (createdAt.isAfter(now)) throw SecurityException("The yt-dlp signing key is dated in the future")
        if (key.validSeconds > 0 && !createdAt.plusSeconds(key.validSeconds).isAfter(now)) {
            throw SecurityException("The yt-dlp signing key has expired")
        }
        return key
    }

    private fun validateSignatureTime(signature: PGPSignature, publishedAtEpochMs: Long?) {
        val now = Instant.now()
        val createdAt = signature.creationTime.toInstant()
        if (createdAt.isAfter(now.plusSeconds(600))) throw SecurityException("Runtime signature is dated in the future")
        val publishedAt = publishedAtEpochMs?.let(Instant::ofEpochMilli)
        if (publishedAt != null) {
            val delta = java.time.Duration.between(publishedAt, createdAt).abs().seconds
            if (delta > 7L * 24 * 60 * 60) throw SecurityException("Runtime signature does not match the release date")
        } else {
            if (!createdAt.isAfter(Instant.parse("2024-01-01T00:00:00Z"))) {
                throw SecurityException("Runtime signature is unexpectedly old")
            }
        }
    }

    companion object {
        private const val MAX_CHECKSUM_BYTES = 1024 * 1024
        private const val MAX_SIGNATURE_BYTES = 128 * 1024
        private val SUPPORTED_HASHES = setOf(HashAlgorithmTags.SHA256, HashAlgorithmTags.SHA384, HashAlgorithmTags.SHA512)
        private val EXPECTED_FINGERPRINT = RuntimeRelease.TRUSTED_SIGNING_KEY_FINGERPRINT
    }
}

object ReleaseChecksumParser {
    private val LINE = Regex("^([a-fA-F0-9]{64}) [ *]([^\\r\\n]+)$")

    fun parse(manifest: String): String {
        val matches = manifest.lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .mapNotNull { line -> LINE.matchEntire(line) }
            .filter { it.groupValues[2] == "yt-dlp" }
            .toList()
        if (matches.size != 1) {
            throw SecurityException("Signed checksum manifest must contain exactly one yt-dlp entry")
        }
        return matches.single().groupValues[1].lowercase()
    }
}
