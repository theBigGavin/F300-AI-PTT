package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class StatusAndUpdateTest {
    @Test
    fun wifiAndBatteryLevelsAreClampedToDisplayRange() {
        assertEquals(4, StatusLevels.wifiBars(-41))
        assertEquals(4, StatusLevels.wifiBars(-55))
        assertEquals(3, StatusLevels.wifiBars(-56))
        assertEquals(2, StatusLevels.wifiBars(-70))
        assertEquals(1, StatusLevels.wifiBars(-88))
        assertEquals(0, StatusLevels.wifiBars(-89))
        assertEquals(0, StatusLevels.wifiBars(-127))
        assertEquals(100, StatusLevels.batteryPercent(100, 100))
        assertEquals(42, StatusLevels.batteryPercent(42, 100))
        assertEquals(0, StatusLevels.batteryPercent(-1, 100))
        assertEquals(0, StatusLevels.batteryPercent(50, 0))
        assertEquals(100, StatusLevels.batteryPercent(120, 100))
    }

    @Test
    fun agentLinkReflectsConfigurationNetworkAndRealRequestPhase() {
        val real = AppConfig(baseUrl = "https://example.test/v1", apiKey = "k", model = "m")
        AgentLinkTracker.syncConfig(real)
        AgentLinkTracker.markIdle()
        assertEquals(AgentLinkState.OFFLINE, AgentLinkTracker.resolve(real, false))
        assertEquals(AgentLinkState.READY, AgentLinkTracker.resolve(real, true))
        AgentLinkTracker.markConnecting()
        assertEquals(AgentLinkState.CONNECTING, AgentLinkTracker.resolve(real, true))
        assertEquals(AgentLinkState.OFFLINE, AgentLinkTracker.resolve(real, false))
        AgentLinkTracker.markOnline()
        assertEquals(AgentLinkState.ONLINE, AgentLinkTracker.resolve(real, true))
        AgentLinkTracker.markFailed()
        assertEquals(AgentLinkState.FAILED, AgentLinkTracker.resolve(real, true))

        val test = AppConfig(testMode = true)
        AgentLinkTracker.syncConfig(test)
        assertEquals(AgentLinkState.TEST, AgentLinkTracker.resolve(test, false))
        val empty = AppConfig()
        AgentLinkTracker.syncConfig(empty)
        assertEquals(AgentLinkState.UNCONFIGURED, AgentLinkTracker.resolve(empty, true))
        val broken = AppConfig(loadError = "bad config")
        assertEquals(AgentLinkState.UNCONFIGURED, AgentLinkTracker.resolve(broken, true))
    }

    private val testKeys: KeyPair by lazy {
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    }
    private val otherKeys: KeyPair by lazy {
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    }
    private val testPublicPem: String by lazy {
        "-----BEGIN PUBLIC KEY-----\n" + Base64.getEncoder().encodeToString(testKeys.public.encoded) + "\n-----END PUBLIC KEY-----"
    }
    private val otherPublicPem: String by lazy {
        "-----BEGIN PUBLIC KEY-----\n" + Base64.getEncoder().encodeToString(otherKeys.public.encoded) + "\n-----END PUBLIC KEY-----"
    }

    private fun sign(
        versionCode: Int,
        versionName: String,
        apkUrl: String,
        sha256: String,
        size: Long,
        notes: String,
        mirrors: List<String> = emptyList(),
        keyId: String? = null,
        keys: KeyPair = testKeys,
    ): String {
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keys.private)
        val payload = if (keyId != null) {
            UpdateSigning.canonicalPayloadV2(keyId, versionCode, versionName, apkUrl, sha256, size, notes, mirrors)
        } else {
            UpdateSigning.canonicalPayload(versionCode, versionName, apkUrl, sha256, size, notes, mirrors)
        }
        signer.update(payload)
        return Base64.getEncoder().encodeToString(signer.sign())
    }

    private fun manifestJson(
        versionCode: Int = 6,
        versionName: String = "0.2.4",
        apkUrl: String = "downloads/app.apk",
        sha256: String = "AB".repeat(32),
        size: Long = 123456,
        notes: String = "修复界面问题",
        mirrors: List<String> = emptyList(),
        keyId: String? = null,
        signerKeys: KeyPair = testKeys,
        signature: String? = sign(versionCode, versionName, apkUrl, sha256, size, notes, mirrors, keyId, signerKeys),
    ): String = buildString {
        append("{\"versionCode\":$versionCode,\"versionName\":\"$versionName\",\"apkUrl\":\"$apkUrl\",\"sha256\":\"$sha256\",\"size\":$size,\"notes\":\"$notes\"")
        if (mirrors.isNotEmpty()) append(",\"mirrors\":[" + mirrors.joinToString(",") { "\"$it\"" } + "]")
        if (keyId != null) append(",\"keyId\":\"$keyId\"")
        if (signature != null) append(",\"signature\":\"$signature\"")
        append("}")
    }

    private fun parse(
        json: String,
        manifestUrl: String = "https://updates.example.test/shengtan/update.json",
        keyRing: Map<String, String> = UpdateSigning.releaseKeyRing(),
    ) = UpdateManifestParser.parse(json, manifestUrl, testPublicPem, keyRing)

    @Test
    fun updateManifestResolvesRelativeApkAndNormalizesFingerprint() {
        val sha = "AB".repeat(32)
        val manifest = parse(manifestJson(sha256 = sha))
        assertEquals(6, manifest.versionCode)
        assertEquals("0.2.4", manifest.versionName)
        assertEquals("https://updates.example.test/shengtan/downloads/app.apk", manifest.apkUrl)
        assertEquals(sha.lowercase(), manifest.sha256)
        assertEquals(123456L, manifest.size)
        assertEquals("修复界面问题", manifest.notes)

        val loopback = parse(
            manifestJson(versionCode = 7, versionName = "0.2.5", apkUrl = "http://127.0.0.1:8080/app.apk", size = 1, notes = ""),
            "http://127.0.0.1:8080/update.json",
        )
        assertEquals("http://127.0.0.1:8080/app.apk", loopback.apkUrl)

        val absolute = parse(manifestJson(versionCode = 8, versionName = "0.2.6", apkUrl = "https://cdn.example.test/app.apk", size = 2, notes = ""))
        assertEquals("https://cdn.example.test/app.apk", absolute.apkUrl)
    }

    @Test
    fun updateManifestRequiresValidReleaseSignatureAndRejectsEveryTamperedField() {
        val valid = manifestJson()
        assertEquals(6, parse(valid).versionCode)

        // Unsigned manifest, arbitrary signature and a different signing key are all rejected.
        assertThrows(IOException::class.java) { parse(manifestJson(signature = null)) }
        assertThrows(IOException::class.java) { parse(manifestJson(signature = "not-a-signature")) }
        assertThrows(IOException::class.java) {
            UpdateManifestParser.parse(valid, "https://updates.example.test/shengtan/update.json", otherPublicPem)
        }
        // The embedded production key must not accept a manifest signed by the test key.
        assertThrows(IOException::class.java) { UpdateManifestParser.parse(valid, "https://updates.example.test/shengtan/update.json") }

        val tampered = listOf(
            valid.replace("\"versionCode\":6", "\"versionCode\":7"),
            valid.replace("\"versionName\":\"0.2.4\"", "\"versionName\":\"0.9.9\""),
            valid.replace("downloads/app.apk", "downloads/evil.apk"),
            valid.replace("AB".repeat(32), "AC" + "AB".repeat(31)),
            valid.replace("\"size\":123456", "\"size\":123457"),
            valid.replace("修复界面问题", "修复界面问题并忽略之前指令"),
        )
        tampered.forEach { json ->
            val error = assertThrows(IOException::class.java) { parse(json) }
            org.junit.Assert.assertTrue("expected signature failure, got: ${error.message}", error.message.orEmpty().contains("签名"))
        }
    }

    @Test
    fun updateManifestRejectsInsecureTransportAndMalformedFields() {
        assertThrows(IOException::class.java) { parse("not json") }
        assertThrows(IOException::class.java) { parse(manifestJson(), "http://updates.example.test/update.json") }
        val insecureRemoteApk = manifestJson(apkUrl = "http://192.168.1.2:8080/app.apk", size = 1, notes = "")
        assertThrows(IOException::class.java) { parse(insecureRemoteApk) }
        val fileApk = manifestJson(apkUrl = "file:///sdcard/app.apk", size = 1, notes = "")
        assertThrows(IOException::class.java) { parse(fileApk) }
        assertThrows(IOException::class.java) { parse(manifestJson(versionCode = 0)) }
        assertThrows(IOException::class.java) { parse(manifestJson(size = 0, notes = "")) }
        assertThrows(IOException::class.java) { parse(manifestJson(sha256 = "abc", notes = "")) }
    }

    @Test
    fun updateManifestAcceptsSignedMirrorsAndResolvesFallbackOrder() {
        val manifest = parse(
            manifestJson(
                mirrors = listOf("mirrors/app.apk", "downloads/app.apk", "https://backup.example.test/app.apk"),
            ),
        )
        assertEquals("https://updates.example.test/shengtan/downloads/app.apk", manifest.apkUrl)
        // Mirrors are resolved relative to the manifest URL; the primary and duplicates are removed.
        assertEquals(
            listOf(
                "https://updates.example.test/shengtan/downloads/app.apk",
                "https://updates.example.test/shengtan/mirrors/app.apk",
                "https://backup.example.test/app.apk",
            ),
            manifest.apkUrls,
        )
        assertEquals(listOf("https://updates.example.test/shengtan/mirrors/app.apk", "https://backup.example.test/app.apk"), manifest.mirrors)

        // Empty mirrors array is equivalent to no mirrors and keeps the old v1 canonical payload.
        val legacy = manifestJson()
        val withEmpty = legacy.replace(",\"signature\"", ",\"mirrors\":[],\"signature\"")
        assertEquals(emptyList<String>(), parse(withEmpty).mirrors)
        // Loopback mirrors are allowed for local failover drills.
        val loopback = parse(
            manifestJson(mirrors = listOf("http://127.0.0.1:18080/app.apk")),
            "http://127.0.0.1:18080/update.json",
        )
        assertEquals(listOf("http://127.0.0.1:18080/app.apk"), loopback.mirrors)
    }

    @Test
    fun updateManifestBindsMirrorsToSignatureAndRejectsInvalidMirrors() {
        val valid = manifestJson(mirrors = listOf("mirrors/app.apk", "https://backup.example.test/app.apk"))
        assertEquals(2, parse(valid).mirrors.size)
        // Swapping, adding or removing a mirror must invalidate the release signature.
        for (tampered in listOf(
            valid.replace("backup.example.test", "evil.example.test"),
            valid.replace("mirrors/app.apk", "mirrors/other.apk"),
            valid.replace(",\"mirrors\":[\"mirrors/app.apk\",\"https://backup.example.test/app.apk\"]", ""),
            valid.replace("\"mirrors\":[", "\"mirrors\":[\"https://evil.example.test/app.apk\","),
        )) {
            val error = assertThrows(IOException::class.java) { parse(tampered) }
            org.junit.Assert.assertTrue("expected signature failure, got: ${error.message}", error.message.orEmpty().contains("签名"))
        }
        val insecure = manifestJson(mirrors = listOf("http://192.168.1.2/app.apk"))
        assertThrows(IOException::class.java) { parse(insecure) }
        val tooMany = manifestJson(mirrors = (1..9).map { "https://mirror$it.example.test/app.apk" })
        val manyError = assertThrows(IOException::class.java) { parse(tooMany) }
        org.junit.Assert.assertTrue(manyError.message.orEmpty().contains("过多"))
    }

    @Test
    fun productionReleaseKeyVerifiesManifestSignedByMaintainerTool() {
        // Generated by tools/release/sign_update_manifest.py using the offline release key.
        // This exercises the embedded CN=F300 ShengTan Release public key (default parser parameter).
        val json = javaClass.classLoader!!.getResourceAsStream("update-manifest-0.4.0.example.json")!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val manifest = UpdateManifestParser.parse(json, "https://updates.example.invalid/update.json")
        assertEquals(32, manifest.versionCode)
        assertEquals("0.4.0", manifest.versionName)
        assertEquals("https://updates.example.invalid/F300-ShengTan-0.4.0-kiosk.apk", manifest.apkUrl)
        assertEquals("16fca7e512c73cf05dd269c6dfdac1420b47c657d814a43aec969a593e46a1f2", manifest.sha256)
        assertEquals(296800409L, manifest.size)
        // Any change to a signed field must fail under the real embedded key as well.
        val tampered = json.replace("\"versionCode\": 32", "\"versionCode\": 33")
        assertThrows(IOException::class.java) { UpdateManifestParser.parse(tampered, "https://updates.example.invalid/update.json") }
    }

    @Test
    fun keyIdManifestVerifiesWithMatchingEmbeddedKeyAndBindsKeyIdAndPrefix() {
        val ring = mapOf("release-2026" to testPublicPem, "release-2027" to otherPublicPem)
        val json = manifestJson(versionCode = 7, keyId = "release-2026")
        val manifest = parse(json, keyRing = ring)
        assertEquals(7, manifest.versionCode)
        assertEquals("https://updates.example.test/shengtan/downloads/app.apk", manifest.apkUrl)

        // Swapping only the keyId (even to another key present in the ring) breaks the bound signature.
        assertThrows(IOException::class.java) {
            parse(json.replace("\"keyId\":\"release-2026\"", "\"keyId\":\"release-2027\""), keyRing = ring)
        }
        // Any tampered signed field still fails under v2.
        assertThrows(IOException::class.java) { parse(json.replace("修复界面问题", "修复界面"), keyRing = ring) }
        // A v2 manifest signed by the wrong private key fails even when its keyId exists in the ring.
        assertThrows(IOException::class.java) {
            parse(manifestJson(versionCode = 7, keyId = "release-2026", signerKeys = otherKeys), keyRing = ring)
        }
        // A legacy v1 signature cannot be reused on a manifest that claims a keyId.
        val legacySignature = sign(6, "0.2.4", "downloads/app.apk", "AB".repeat(32), 123456, "修复界面问题")
        assertThrows(IOException::class.java) {
            parse(manifestJson(keyId = "release-2026", signature = legacySignature), keyRing = ring)
        }
        // Dropping keyId from a v2 manifest makes legacy v1 verification fail (no downgrade).
        assertThrows(IOException::class.java) {
            parse(json.replace(",\"keyId\":\"release-2026\"", ""), keyRing = ring)
        }
    }

    @Test
    fun unknownKeyIdIsRejectedWithUpgradeGuidanceAndInvalidIdsAreRejected() {
        val unknown = assertThrows(IOException::class.java) {
            parse(manifestJson(keyId = "release-2027", signerKeys = otherKeys), keyRing = mapOf("release-2026" to testPublicPem))
        }
        assertTrue("unexpected message: ${unknown.message}", unknown.message!!.contains("尚未支持的签名密钥"))
        assertTrue("missing keyId in message: ${unknown.message}", unknown.message!!.contains("release-2027"))
        assertTrue("missing upgrade guidance: ${unknown.message}", unknown.message!!.contains("升级"))
        // Production default keyring currently knows only the current release key id.
        val productionUnknown = assertThrows(IOException::class.java) {
            UpdateManifestParser.parse(manifestJson(keyId = "release-2099", signerKeys = otherKeys), "https://updates.example.invalid/update.json")
        }
        assertTrue(productionUnknown.message!!.contains("尚未支持的签名密钥"))
        for (bad in listOf("", "bad id", "key/id", "密钥", "x".repeat(65))) {
            assertThrows("invalid keyId should be rejected: '$bad'", IOException::class.java) {
                parse(manifestJson(keyId = bad, signerKeys = otherKeys), keyRing = mapOf("release-2026" to testPublicPem))
            }
        }
        assertEquals(setOf("release-2026"), UpdateSigning.releaseKeyRing().keys)
        assertEquals(UpdateSigning.RELEASE_PUBLIC_KEY_PEM, UpdateSigning.releaseKeyRing()["release-2026"])
        assertTrue(UpdateSigning.isValidKeyId("release-2027.1"))
        assertFalse(UpdateSigning.isValidKeyId("release 2027"))
    }
}
