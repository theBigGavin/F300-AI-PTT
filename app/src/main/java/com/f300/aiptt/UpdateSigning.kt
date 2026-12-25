package com.f300.aiptt

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import java.net.URI
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Verifies update manifests with the RSA-2048 release key. The manifest is untrusted input:
 * HTTPS protects transport, the signature binds versionCode/versionName/apkUrl/sha256/size/notes
 * (and optional mirror URLs) to the maintainer's release key, and the downloaded APK is then
 * checked against the signed sha256+size+versionCode before install.
 */
@OptIn(ExperimentalEncodingApi::class)
internal object UpdateSigning {
    const val CANONICAL_PREFIX = "f300-update-v1"
    const val CANONICAL_PREFIX_V2 = "f300-update-v2"

    /** Key id for the current release key. Manifests without keyId keep using the legacy v1 payload. */
    const val RELEASE_KEY_ID = "release-2026"
    const val MAX_KEY_ID_LENGTH = 64

    /** Public key of CN=F300 ShengTan Release (SHA-256 238906f6…c252ed). Not a secret. */
    const val RELEASE_PUBLIC_KEY_PEM = """-----BEGIN PUBLIC KEY-----
MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA751H5g6Gs40m3yp+cMio
c15KVtfng9y/VxCwt74E+YOxUVG/kaA1SwhYZOJoNBo+z5y5IkQEXh/5Y6Z5QjyI
K1CxCJealbDGJN/GgtITiWS5W8MvsYqUNzKKVnXxveAKQ4UtnRtu4ZT+qIZvxDs7
w2CwjG+YEBpXrAwSZ3bbwcKPmrJfc2bfIBzL2QahgFA7OgijgXskR+HE0gUvXZBw
JaWtpzi9mR7AQ8wb7owE5Rpxi5cdahKBvqKzoiIqNVBOe2SB65GNc2AiAZckuQqi
iNq8qfg4xl02abhTGK9A0lXXIJtSLQ5+IWNvRNwYIhlZ1iTrsphSstNaFG8NXAVN
8wIDAQAB
-----END PUBLIC KEY-----"""

    /**
     * Public keys this build can verify by `keyId` (Round 134 key-rotation readiness).
     *
     * Rotation is staged: (1) generate the next release keypair offline; add it here under a new id
     * in a build that still ships signed with the current key; (2) after the fleet has that build,
     * publish manifests carrying `keyId` + v2 signature; (3) later builds may demote/remove the old
     * key. This build intentionally contains only the current key; unknown keyIds are rejected with
     * an explicit message rather than falling back to legacy v1 verification.
     */
    private val RELEASE_KEYS: Map<String, String> = mapOf(RELEASE_KEY_ID to RELEASE_PUBLIC_KEY_PEM)

    /** Snapshot of the embedded keyring (tests may pass their own map to [UpdateManifestParser.parse]). */
    fun releaseKeyRing(): Map<String, String> = RELEASE_KEYS.toMap()

    fun isValidKeyId(keyId: String): Boolean =
        keyId.length in 1..MAX_KEY_ID_LENGTH && Regex("^[A-Za-z0-9._-]+$").matches(keyId)

    fun canonicalPayload(
        versionCode: Int,
        versionName: String,
        apkUrl: String,
        sha256: String,
        size: Long,
        notes: String,
        mirrors: List<String> = emptyList(),
    ): ByteArray {
        val lines = mutableListOf(
            CANONICAL_PREFIX,
            versionCode.toString(),
            versionName.trim(),
            apkUrl.trim(),
            sha256.trim().lowercase(),
            size.toString(),
            notes.trim(),
        )
        // Backwards compatible: manifests without mirrors keep the exact v1 payload. When mirrors
        // are present they are appended after a "mirrors" marker so every fallback URL is bound by
        // the release signature and cannot be swapped for an attacker-controlled host.
        if (mirrors.isNotEmpty()) {
            lines += "mirrors"
            mirrors.forEach { lines += it.trim() }
        }
        return lines.joinToString("\n").toByteArray(Charsets.UTF_8)
    }

    /**
     * Canonical payload for keyId-bound (v2) manifests: `f300-update-v2`, keyId, then the same
     * fields/order as v1 (optional mirrors block appended identically). The different prefix and the
     * bound keyId prevent a v2 manifest from being replayed as v1 (or vice versa).
     */
    fun canonicalPayloadV2(
        keyId: String,
        versionCode: Int,
        versionName: String,
        apkUrl: String,
        sha256: String,
        size: Long,
        notes: String,
        mirrors: List<String> = emptyList(),
    ): ByteArray {
        val lines = mutableListOf(
            CANONICAL_PREFIX_V2,
            keyId.trim(),
            versionCode.toString(),
            versionName.trim(),
            apkUrl.trim(),
            sha256.trim().lowercase(),
            size.toString(),
            notes.trim(),
        )
        if (mirrors.isNotEmpty()) {
            lines += "mirrors"
            mirrors.forEach { lines += it.trim() }
        }
        return lines.joinToString("\n").toByteArray(Charsets.UTF_8)
    }

    fun verify(
        versionCode: Int,
        versionName: String,
        apkUrl: String,
        sha256: String,
        size: Long,
        notes: String,
        signatureBase64: String,
        publicKeyPem: String = RELEASE_PUBLIC_KEY_PEM,
        mirrors: List<String> = emptyList(),
    ): Boolean {
        return try {
            val signatureBytes = Base64.decode(signatureBase64.trim())
            val der = Base64.decode(publicKeyPem.lineSequence().filterNot { it.startsWith("-----") }.joinToString("").trim())
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
            Signature.getInstance("SHA256withRSA").run {
                initVerify(publicKey)
                update(canonicalPayload(versionCode, versionName, apkUrl, sha256, size, notes, mirrors))
                verify(signatureBytes)
            }
        } catch (_: Throwable) {
            false
        }
    }

    /** Verifies a keyId-bound v2 manifest signature against [publicKeyPem] (the key selected for that id). */
    fun verifyWithKeyId(
        keyId: String,
        versionCode: Int,
        versionName: String,
        apkUrl: String,
        sha256: String,
        size: Long,
        notes: String,
        signatureBase64: String,
        publicKeyPem: String,
        mirrors: List<String> = emptyList(),
    ): Boolean {
        return try {
            val signatureBytes = Base64.decode(signatureBase64.trim())
            val der = Base64.decode(publicKeyPem.lineSequence().filterNot { it.startsWith("-----") }.joinToString("").trim())
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
            Signature.getInstance("SHA256withRSA").run {
                initVerify(publicKey)
                update(canonicalPayloadV2(keyId, versionCode, versionName, apkUrl, sha256, size, notes, mirrors))
                verify(signatureBytes)
            }
        } catch (_: Throwable) {
            false
        }
    }

    /** HTTPS is required everywhere except explicit loopback HTTP used for local update tests. */
    fun isSecureHttpUrl(url: String, allowLoopbackHttp: Boolean = true): Boolean {
        val uri = try { URI(url.trim()) } catch (_: Exception) { return false }
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (host.isBlank()) return false
        return when (scheme) {
            "https" -> true
            "http" -> allowLoopbackHttp && (host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]")
            else -> false
        }
    }
}
