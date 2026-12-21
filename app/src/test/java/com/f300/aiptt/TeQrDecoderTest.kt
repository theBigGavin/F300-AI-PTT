package com.f300.aiptt

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeQrDecoderTest {
    private val invite = AgentInvite(
        "HOME-02", "家中工作站", "agent-home-02", "secret-0123456789abcdef", 18102,
        "7F3A 91C2 4D8E C9E1", 2_000_000_000L, frpsAddr = "121.9.219.163", frpsPort = 50193, frpsToken = "frps-token-0123456789",
        apiToken = "agent-api-token-0123456789abcdef",
    )

    @Test
    fun generatedInviteQrDecodesFromNv21AndValidates() {
        val raw = AgentInviteCodec.encode(invite)
        val nv21 = qrToNv21(raw, 360, 360)
        assertEquals(raw, TeQrDecoder.decodeNv21(nv21, 360, 360))
        assertEquals(invite, TeQrDecoder.decodeInvite(nv21, 360, 360, 1_900_000_000L))
        assertNull(TeQrDecoder.decodeInvite(nv21, 360, 360, 2_000_000_001L))
    }

    @Test
    fun nonInviteQrIsIgnoredAndGarbageIsSafe() {
        val nv21 = qrToNv21("https://example.com/not-an-invite", 300, 300)
        assertNotNull(TeQrDecoder.decodeNv21(nv21, 300, 300))
        assertNull(TeQrDecoder.decodeInvite(nv21, 300, 300, 1L))
        assertNull(TeQrDecoder.decodeNv21(ByteArray(8), 300, 300))
        assertNull(TeQrDecoder.decodeInvite(ByteArray(300 * 300 * 3 / 2), 300, 300, 1L))
    }

    @Test
    fun portraitCameraFramesDecodeInBothQuarterTurns() {
        val raw = AgentInviteCodec.encode(invite)
        // A non-square sensor frame also exercises the packed luminance dimensions.
        val landscape = qrToNv21(raw, 480, 360)
        for (degrees in intArrayOf(90, 270)) {
            val rotated = TeQrDecoder.rotateLuma90(landscape, 480, 360, degrees)
            assertEquals(360, rotated.second); assertEquals(480, rotated.third)
            val decoded = TeQrDecoder.decodeNv21(rotated.first, rotated.second, rotated.third, tryHarder = false, tryRotated = true)
            assertEquals(raw, decoded)
            val parsed = TeQrDecoder.decodeInvite(rotated.first, rotated.second, rotated.third, 1_900_000_000L)
            assertEquals(invite, parsed)
        }
    }

    @Test
    fun denseVersion16InviteDecodesFromVgaPreviewWithProductionTryHarderFalse() {
        // Mirrors the current DSH invite: 48-char frpsToken/secretKey/apiToken + Chinese name.
        val dense = AgentInvite(
            "DSH-LOCAL", "DSH 桌面 Agent", "f300-dsh-local",
            "stcp-secret-0123456789abcdef-0123456789abcdef-01", 18102,
            "3A19AB44D9873BFD31E10F831DCBAF4A63C78E97FFD0E0B413B912AF6246B0A8", 1_900_000_000L,
            frpsAddr = "121.9.219.163", frpsPort = 50193,
            frpsToken = "frps-secret-token-0123456789abcdef-0123456789ab",
            apiToken = "bridge-api-token-0123456789abcdef-0123456789ab",
        )
        val raw = AgentInviteCodec.encode(dense)
        assertTrue("expected a dense >400-char invite, got ${raw.length}", raw.length > 400)
        // Camera1 preview is 640x480 NV21; the QR is displayed on another screen and may fill
        // only part of the frame. 300px square is a realistic mid-distance capture.
        val landscape = qrInVgaFrame(raw, 640, 480, qrSize = 300)
        for (degrees in intArrayOf(90, 270)) {
            val rotated = TeQrDecoder.rotateLuma90(landscape, 640, 480, degrees)
            val decoded = TeQrDecoder.decodeNv21(rotated.first, rotated.second, rotated.third, tryHarder = false, tryRotated = true)
            assertEquals("dense invite failed at rotation $degrees", raw, decoded)
        }
    }

    @Test
    fun zxingHandlesQuarterTurnedDenseQrWithoutExtraRotatedPasses() {
        val raw = AgentInviteCodec.encode(invite)
        val landscape = qrInVgaFrame(raw, 640, 480, qrSize = 300)
        val rotated = TeQrDecoder.rotateLuma90(landscape, 640, 480, 90)
        // Camera1 back-camera callbacks arrive in sensor orientation (QR appears sideways).
        // ZXing's detector finds it without rotating the luma plane, which avoids two extra
        // full-frame decodes per preview frame on the device.
        assertEquals(raw, TeQrDecoder.decodeNv21(rotated.first, rotated.second, rotated.third, tryHarder = false, tryRotated = false))
    }

    private fun qrToNv21(text: String, width: Int, height: Int): ByteArray {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, width, height, mapOf(EncodeHintType.MARGIN to 2))
        val out = ByteArray(width * height * 3 / 2)
        for (y in 0 until height) for (x in 0 until width) {
            out[y * width + x] = if (matrix.get(x, y)) 0 else 255.toByte()
        }
        for (i in width * height until out.size) out[i] = 128.toByte()
        return out
    }

    private fun qrInVgaFrame(text: String, width: Int, height: Int, qrSize: Int): ByteArray {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, qrSize, qrSize, mapOf(EncodeHintType.MARGIN to 2))
        val out = ByteArray(width * height * 3 / 2) { 255.toByte() }
        val left = (width - qrSize) / 2
        val top = (height - qrSize) / 2
        for (y in 0 until qrSize) for (x in 0 until qrSize) {
            out[(top + y) * width + left + x] = if (matrix.get(x, y)) 0 else 255.toByte()
        }
        for (i in width * height until out.size) out[i] = 128.toByte()
        return out
    }
}
