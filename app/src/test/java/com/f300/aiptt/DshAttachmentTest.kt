package com.f300.aiptt

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

/** R161: host DSH attachment inventory, verified download, and safe local-copy storage. */
class DshAttachmentTest {
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test
    fun parsesHostObjectMetadataAndFormatsChineseRows() {
        val pngId = "a".repeat(64)
        val jpgId = "b".repeat(64)
        val rawId = "c".repeat(64)
        val text = """
            {"status":"ok","readOnly":true,"maxObjectBytes":33554432,"total":4,"totalBytes":489123,"limit":3,"offset":0,"items":[
              {"id":"$pngId","bytes":141033,"modifiedAt":1797593125000,"mediaType":"image/png","kind":"image","width":480,"height":800},
              {"id":"$jpgId","bytes":105801,"modifiedAt":1797592800000,"mediaType":"image/jpeg","kind":"image","width":null,"height":null},
              {"id":"not-an-id","bytes":1,"modifiedAt":1,"mediaType":"image/png","kind":"image"},
              {"id":"$rawId","bytes":674,"modifiedAt":1797592000000,"mediaType":"application/octet-stream","kind":"file","width":0,"height":0}
            ]}
        """.trimIndent()
        val parsed = DshAttachmentJson.parseList(text)
        assertTrue(parsed.ok)
        assertEquals(4, parsed.total)
        assertEquals(489123L, parsed.totalBytes)
        assertEquals(3, parsed.limit)
        assertEquals(3, parsed.items.size)
        val png = parsed.items[0]
        assertEquals(pngId, png.id)
        assertEquals("image/png", png.mediaType)
        assertTrue(png.isImage)
        assertEquals(480, png.width ?: -1)
        assertEquals(800, png.height ?: -1)
        assertEquals("png", png.extension)
        assertEquals("PNG 图片", DshAttachmentFormat.typeLabel(png))
        assertEquals("图片 1 · PNG 图片", DshAttachmentFormat.title(0, png))
        val pngDetail = DshAttachmentFormat.detail(png)
        assertTrue(pngDetail.startsWith("480×800 · 137.7 KB · "))
        assertEquals("dsh-${pngId.take(12)}.png", DshAttachmentFormat.fileStem(png))
        val jpg = parsed.items[1]
        assertNull(jpg.width)
        assertEquals("jpg", jpg.extension)
        assertEquals("JPEG 图片", DshAttachmentFormat.typeLabel(jpg))
        assertTrue(DshAttachmentFormat.detail(jpg).startsWith("103.3 KB · "))
        val raw = parsed.items[2]
        assertNull(raw.width)
        assertNull(raw.height)
        assertFalse(raw.isImage)
        assertEquals("bin", raw.extension)
        assertEquals("文件对象", DshAttachmentFormat.typeLabel(raw))
        assertEquals("附件 3 · 文件对象", DshAttachmentFormat.title(2, raw))
        assertFalse(DshAttachmentFormat.isValidId("../etc/passwd"))
        assertFalse(DshAttachmentFormat.isValidId(pngId.uppercase()))
        assertTrue(DshAttachmentFormat.isValidId(pngId))
    }

    @Test
    fun parsesListErrorsAndMalformedResponses() {
        val error = DshAttachmentJson.parseList("""{"status":"error","error":{"code":"attachment_not_found","message":"主机附件对象不存在。"}}""")
        assertFalse(error.ok)
        assertEquals("attachment_not_found", error.errorCode)
        assertEquals("主机附件对象不存在。", error.errorMessage)
        val http = DshAttachmentJson.errorResponse("""{"error":{"message":"gateway failed"}}""", "http_502", "无法读取。")
        assertFalse(http.ok)
        assertEquals("http_502", http.errorCode)
        assertEquals("gateway failed", http.errorMessage)
        val plain = DshAttachmentJson.errorResponse("not json", "http_502", "无法读取。")
        assertEquals("http_502", plain.errorCode)
        assertFalse(DshAttachmentJson.parseList("not json").ok)
    }

    @Test
    fun savesOnlyDigestVerifiedCopiesAtomicallyAndStaysInsideAttachmentsDir() {
        val dir = Files.createTempDirectory("f300-attachments-test").toFile()
        try {
            val bytes = ByteArray(64) { (it * 7 + 3).toByte() }
            val id = sha256(bytes)
            val saved = StorageManager.saveAttachmentBytes(dir, id, bytes, "image/png")
            assertEquals("dsh-${id.take(12)}.png", saved.name)
            assertEquals(dir.canonicalFile, saved.parentFile?.canonicalFile)
            assertArrayEquals(bytes, saved.readBytes())
            val snapshot = StorageManager.stats(dir)
            assertEquals(bytes.size.toLong() to 1, snapshot)
            assertEquals("same verified object is idempotent", saved, StorageManager.saveAttachmentBytes(dir, id, bytes, "image/png"))
            assertEquals(bytes.size.toLong() to 1, StorageManager.stats(dir))

            val wrongBytes = ByteArray(64) { 9 }
            val wrongId = sha256(wrongBytes)
            try {
                StorageManager.saveAttachmentBytes(dir, id, wrongBytes, "image/png")
                throw AssertionError("digest mismatch must be rejected")
            } catch (expected: IOException) {
                assertTrue(expected.message.orEmpty().contains("摘要"))
            }
            try {
                StorageManager.saveAttachmentBytes(dir, "../escape", bytes, "image/png")
                throw AssertionError("malformed id must be rejected")
            } catch (expected: IOException) {
                assertTrue(expected.message.orEmpty().contains("标识"))
            }
            assertNull(StorageManager.attachmentTarget(dir, "../escape", "image/png"))
            assertFalse(File(dir.parentFile, "escape.png").exists())
            val other = StorageManager.saveAttachmentBytes(dir, wrongId, wrongBytes, "application/octet-stream")
            assertTrue(other.name.endsWith(".bin"))
            assertEquals(2, dir.listFiles().orEmpty().count { it.isFile })
            assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clientListsDownloadsVerifiesDigestAndSurfacesErrors() {
        val bytes = "verified-image-bytes-for-f300".toByteArray()
        val id = sha256(bytes)
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok","readOnly":true,"total":1,"totalBytes":${bytes.size},"limit":7,"offset":0,"items":[{"id":"$id","bytes":${bytes.size},"modifiedAt":1797593125000,"mediaType":"image/png","kind":"image","width":480,"height":800}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(String(bytes)))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody("tampered payload"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"status":"error","error":{"code":"attachment_not_found","message":"主机附件对象不存在、已被移走或超过下载上限。"}}"""))
        server.start()
        try {
            val config = AppConfig(baseUrl = server.url("/v1").toString().trimEnd('/'), apiKey = "attach-secret", model = "dsh-a2ui")
            val client = OpenAiClient()
            val listed = client.fetchHostAttachments(config, limit = 7)
            assertTrue(listed.ok)
            assertEquals(1, listed.total)
            assertEquals(id, listed.items.single().id)
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("/shengtan/attachments?limit=7&offset=0", get.path)
            assertEquals("Bearer attach-secret", get.getHeader("Authorization"))

            val downloaded = client.downloadHostAttachment(config, id)
            assertTrue(downloaded.ok)
            assertEquals("image/png", downloaded.mediaType)
            assertArrayEquals(bytes, downloaded.bytes)
            val downloadReq = server.takeRequest()
            assertEquals("/shengtan/attachments/$id", downloadReq.path)
            assertEquals("Bearer attach-secret", downloadReq.getHeader("Authorization"))

            val tampered = client.downloadHostAttachment(config, id)
            assertFalse(tampered.ok)
            assertEquals("integrity_error", tampered.errorCode)
            assertTrue(tampered.errorMessage.contains("未保存"))
            assertTrue(tampered.bytes.isEmpty())

            val missing = client.downloadHostAttachment(config, id)
            assertFalse(missing.ok)
            assertEquals("attachment_not_found", missing.errorCode)
            assertTrue(missing.errorMessage.contains("不存在"))

            val invalid = client.downloadHostAttachment(config, "../escape")
            assertFalse(invalid.ok)
            assertEquals("invalid_attachment_id", invalid.errorCode)
        } finally {
            server.shutdown()
        }
    }
}
