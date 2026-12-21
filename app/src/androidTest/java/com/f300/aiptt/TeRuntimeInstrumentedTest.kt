package com.f300.aiptt

import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * On-device verification for the real Agent path. The ephemeral invite is staged by the test
 * harness in the app's external files directory and points at a local frps reachable through
 * `adb reverse`; no production token or Agent secret lives in source or evidence.
 */
@RunWith(AndroidJUnit4::class)
class TeRuntimeInstrumentedTest {
    @Test
    fun bundledFrpcUnpacksExecutesAndReturnsRealDshA2uiThroughStcp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val inviteFile = File(target.getExternalFilesDir(null), "e2e-invite.txt")
        assertTrue("Missing ephemeral invite: ${inviteFile.absolutePath}", inviteFile.isFile)
        val raw = inviteFile.readText(Charsets.UTF_8).trim()
        val runtime = TeAgentRuntime.shared(target)
        var failure: Throwable? = null
        val evidence = JSONObject()
            .put("schema", "shengtan.f300.e2e/1")
            .put("testedAt", java.util.Date().toString())
            .put("device", JSONObject()
                .put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL).put("device", Build.DEVICE)
                .put("androidRelease", Build.VERSION.RELEASE).put("sdkInt", Build.VERSION.SDK_INT)
                .put("supportedAbis", JSONArray(Build.SUPPORTED_ABIS.toList())))
            .put("app", JSONObject().put("package", target.packageName).put("versionName", BuildConfig.VERSION_NAME).put("versionCode", BuildConfig.VERSION_CODE))
        try {
            val existing = runtime.list().firstOrNull { it.agentId == "DSH-E2E" }
            if (existing != null) runtime.unbind(existing.agentId)
            val record = runtime.bindQr(raw)
            assertEquals("DSH-E2E", record.agentId)
            assertEquals(record.agentId, runtime.current()?.agentId)
            val binary = File(target.noBackupFilesDir, "frp/frpc")
            val startDeadline = SystemClock.elapsedRealtime() + 15_000
            while (SystemClock.elapsedRealtime() < startDeadline) {
                val s = runtime.frpState()
                if (s.pid > 0L || s.phase == "ERROR" || s.phase == "RUNNING") break
                Thread.sleep(100)
            }
            assertTrue("Bundled frpc was not extracted: ${binary.absolutePath}", binary.isFile)
            assertEquals("Extracted binary size differs from bundled asset", EmbeddedFrp.FRPC_SIZE, binary.length())
            assertTrue("Extracted frpc is not executable", binary.canExecute())
            val digest = sha256(binary)
            assertEquals("Extracted binary SHA-256 differs from pinned frpc asset", EXPECTED_SHA256, digest)
            val loggedIn = runtime.frp.awaitLogin(15_000)
            val state = runtime.frpState()
            val cmdline = if (state.pid > 0) try { File("/proc/${state.pid}/cmdline").readBytes().toString(Charsets.UTF_8).replace('\u0000', ' ').trim() } catch (_: Throwable) { "" } else ""
            evidence.put("bundledFrpc", JSONObject()
                .put("asset", "assets/frp/frpc-arm").put("expectedSize", EmbeddedFrp.FRPC_SIZE).put("expectedSha256", EXPECTED_SHA256)
                .put("extractedTo", "no_backup/frp/frpc").put("extractedSize", binary.length()).put("extractedSha256", digest)
                .put("executable", binary.canExecute()).put("pid", state.pid).put("processAlive", runtime.frp.isRunning())
                .put("phase", state.phase).put("cmdlineContainsFrpc", cmdline.contains("/frpc")))
            assertTrue("Built-in frpc did not log in: phase=${state.phase} detail=${state.detail}", loggedIn)
            assertEquals("RUNNING", state.phase)
            assertTrue("frpc process pid was not observed", state.pid > 0L)
            assertTrue("frpc child process is not alive", runtime.frp.isRunning())
            assertTrue("frpc child process cmdline did not name the extracted binary: $cmdline", cmdline.contains("/frpc"))
            val portDeadline = SystemClock.elapsedRealtime() + 15_000
            var portOpen = false
            while (SystemClock.elapsedRealtime() < portDeadline) {
                if (runtime.frp.probeLocalPort(record.bindPort, 800)) { portOpen = true; break }
                Thread.sleep(200)
            }
            evidence.put("tunnel", JSONObject().put("localBindPort", record.bindPort).put("visitorPortConnect", portOpen))
            assertTrue("frpc visitor local port ${record.bindPort} did not open", portOpen)
            val base = "http://127.0.0.1:${record.bindPort}"
            val health = http("$base/health", null)
            assertEquals(200, health.first)
            val healthJson = JSONObject(health.third)
            assertEquals("ok", healthJson.optString("status"))
            assertEquals("a2ui/1", healthJson.optString("protocol"))
            evidence.put("tunnel", evidence.getJSONObject("tunnel").put("healthHttp", health.first).put("protocol", healthJson.optString("protocol")).put("plugin", healthJson.optString("plugin")))

            val prompt = "请只回复这一句：声谈 F300 真机 frpc 与 DSH 桥接测试通过。"
            val request = JSONObject()
                .put("model", "dsh-a2ui")
                .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", "你是声谈语音助手。回答简短，适合直接朗读。"))
                    .put(JSONObject().put("role", "user").put("content", prompt)))
                .toString()
            val reply = http("$base/v1/chat/completions", request, readTimeoutMs = 150_000)
            evidence.put("chat", JSONObject().put("httpStatus", reply.first).put("sessionHeader", reply.second["X-DSH-Session-Id"].orEmpty()).put("protocolHeader", reply.second["X-DSH-Protocol"].orEmpty()))
            assertEquals("Unexpected HTTP status: ${reply.third.take(300)}", 200, reply.first)
            val body = JSONObject(reply.third)
            val content = body.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            val envelope = JSONObject(content)
            assertEquals("a2ui/1", envelope.getString("f300"))
            val speak = envelope.getString("speak")
            assertTrue("speak must be the real nonblank model answer", speak.isNotBlank())
            val message = envelope.getJSONArray("messages").getJSONObject(0)
            assertEquals("1.0", message.getString("version"))
            val create = message.getJSONObject("createSurface")
            val surfaceId = create.getString("surfaceId")
            assertEquals(A2uiProtocol.VOICE_CATALOG_ID, create.getString("catalogId"))
            val components = create.getJSONArray("components")
            var root: JSONObject? = null
            for (i in 0 until components.length()) if (components.getJSONObject(i).optString("id") == "root") root = components.getJSONObject(i)
            assertNotNull("A2UI root component missing", root)
            val rootComponent = root!!
            assertEquals("VoiceReply", rootComponent.getString("component"))
            val replyText = rootComponent.getString("text")
            assertEquals("VoiceReply text should be the real assistant reply", speak, replyText)
            assertTrue("VoiceReply must not be an empty or canned local placeholder", replyText.isNotBlank() && !replyText.startsWith("本机测试回复"))
            assertTrue("VoiceReply should identify the DSH source", rootComponent.getString("meta").contains("DSH"))
            evidence.put("chat", evidence.getJSONObject("chat")
                .put("httpContentType", reply.second["Content-Type"].orEmpty())
                .put("model", body.optString("model")).put("envelope", "a2ui/1").put("surfaceId", surfaceId)
                .put("component", rootComponent.getString("component")).put("label", rootComponent.getString("label")).put("meta", rootComponent.getString("meta"))
                .put("replyText", replyText).put("speakMatchesText", speak == replyText))
            // The Android parser must accept the very bytes returned over the real tunnel.
            val parsed = A2uiReplyParser.parse(content)
            assertTrue("Android parser rejected live envelope", parsed.structured)
            assertEquals(replyText, parsed.speechText)
            val store = A2uiStore()
            assertTrue("Android store rejected live surfaces", A2uiReplyParser.apply(store, parsed))
            assertEquals("VoiceReply", store.surface(surfaceId)?.components?.get("root")?.optString("component"))
            evidence.put("androidParser", JSONObject().put("structured", parsed.structured).put("storedSurfaceId", store.surface(surfaceId)?.id))
            evidence.put("passed", true)
        } catch (error: Throwable) {
            failure = error
            evidence.put("passed", false).put("failure", "${error.javaClass.simpleName}: ${error.message.orEmpty().take(300)}")
            throw error
        } finally {
            try { runtime.unbind("DSH-E2E") } catch (_: Throwable) {}
            runtime.stop()
            val output = File(target.getExternalFilesDir(null), "e2e-frp-a2ui-evidence.json")
            output.writeText(evidence.toString(2), Charsets.UTF_8)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer); if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { String.format(Locale.US, "%02X", it) }
    }

    private fun http(url: String, body: String?, readTimeoutMs: Int = 10_000): Triple<Int, Map<String, String>, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = if (body == null) "GET" else "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = readTimeoutMs
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val headers = HashMap<String, String>()
            for ((name, values) in connection.headerFields) if (name != null && values.isNotEmpty()) headers[name] = values.joinToString(",")
            return Triple(code, headers, text)
        } finally { connection.disconnect() }
    }

    companion object {
        private const val EXPECTED_SHA256 = "2520ECAA6B6A476AFE37BF82837C4249651F35A6A4C22B9D9949897B4C1B1876"
    }
}
