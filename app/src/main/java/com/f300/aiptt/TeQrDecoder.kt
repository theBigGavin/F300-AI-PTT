package com.f300.aiptt

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * Offline QR decoder for Camera1 preview frames. NV21/YUV420 planar data maps directly to a
 * luminance plane, so no Play Services or bitmap allocation is required per frame.
 */
internal object TeQrDecoder {
    /** ROI coordinates are in camera pixels; pass null to inspect the whole frame. */
    data class Roi(val left: Int, val top: Int, val width: Int, val height: Int)

    fun decodeNv21(data: ByteArray, width: Int, height: Int, roi: Roi? = null, tryHarder: Boolean = true, tryRotated: Boolean = true): String? {
        if (width <= 0 || height <= 0 || data.size < width * height) return null
        decodeFrame(data, width, height, roi, tryHarder)?.let { return it }
        // Camera1 preview callbacks stay in sensor orientation. Try both portrait rotations so the
        // same offline decoder works for back (90°) and front (270°) cameras without Play Services.
        if (tryRotated && roi == null) {
            for (degrees in intArrayOf(90, 270)) {
                val rotated = rotateLuma90(data, width, height, degrees)
                decodeFrame(rotated.first, rotated.second, rotated.third, null, tryHarder)?.let { return it }
            }
        }
        return null
    }

    private fun decodeFrame(data: ByteArray, width: Int, height: Int, roi: Roi?, tryHarder: Boolean): String? {
        val area = roi?.let {
            val l = it.left.coerceIn(0, width - 1); val t = it.top.coerceIn(0, height - 1)
            Roi(l, t, it.width.coerceIn(1, width - l), it.height.coerceIn(1, height - t))
        } ?: Roi(0, 0, width, height)
        return try {
            val source = PlanarYUVLuminanceSource(data, width, height, area.left, area.top, area.width, area.height, false)
            val hints = if (tryHarder) mapOf(DecodeHintType.TRY_HARDER to true) else emptyMap()
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), hints)?.text
        } catch (_: Throwable) {
            null // NotFoundException is normal while the camera is moving.
        }
    }

    /**
     * Rotates the luminance plane clockwise while keeping a neutral NV21 chroma tail.
     * Returns the packed frame plus its new width and height.
     */
    internal fun rotateLuma90(data: ByteArray, width: Int, height: Int, degrees: Int): Triple<ByteArray, Int, Int> {
        val quarter = ((degrees % 360) + 360) % 360
        require(quarter == 90 || quarter == 270) { "only quarter turns are supported" }
        val outW = height
        val outH = width
        val out = ByteArray(outW * outH * 3 / 2)
        out.fill(128.toByte(), outW * outH, out.size)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (quarter == 90) {
                    val nx = height - 1 - y
                    val ny = x
                    out[ny * outW + nx] = data[row + x]
                } else {
                    val nx = y
                    val ny = width - 1 - x
                    out[ny * outW + nx] = data[row + x]
                }
            }
        }
        return Triple(out, outW, outH)
    }

    /** Converts a decoded ZXing result into a validated ShengTan invite. */
    fun decodeInvite(data: ByteArray, width: Int, height: Int, nowSeconds: Long = System.currentTimeMillis() / 1000): AgentInvite? {
        val raw = decodeNv21(data, width, height) ?: return null
        if (!raw.startsWith("f300://pair?")) return null
        return try { AgentInviteCodec.decode(raw, nowSeconds) } catch (_: Throwable) { null }
    }
}
