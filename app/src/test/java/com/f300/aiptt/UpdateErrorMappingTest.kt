package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

class UpdateErrorMappingTest {
    @Test
    fun platformNetworkErrorsBecomeFriendlyChinese() {
        assertEquals(
            "无法解析更新服务器地址，请检查网络或更新地址",
            readableUpdateError(UnknownHostException("Unable to resolve host \"updates.example.com\": No address associated with hostname")),
        )
        assertEquals("网络超时，请检查 WiFi 后重试", readableUpdateError(SocketTimeoutException("connect timed out")))
        assertEquals("网络超时，请检查 WiFi 后重试", readableUpdateError(SocketTimeoutException("Read timed out")))
        assertEquals(
            "无法连接更新服务器，请检查 WiFi 或稍后重试",
            readableUpdateError(ConnectException("Failed to connect to /127.0.0.1:18080")),
        )
        assertEquals(
            "无法连接更新服务器，请检查 WiFi 或稍后重试",
            readableUpdateError(NoRouteToHostException("No route to host")),
        )
        assertEquals(
            "与更新服务器的安全连接失败（TLS/证书校验未通过）",
            readableUpdateError(SSLHandshakeException("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.")),
        )
        assertEquals(
            "与更新服务器的安全连接失败（TLS/证书校验未通过）",
            readableUpdateError(SSLException("Connection closed by peer")),
        )
        assertEquals(
            "更新地址必须使用 HTTPS（本机回环测试可用 HTTP）",
            readableUpdateError(IOException("Cleartext HTTP traffic to example.com not permitted")),
        )
    }

    @Test
    fun appAuthoredChineseMessagesPassThroughUnchanged() {
        val messages = listOf(
            "更新清单签名验证失败：内容可能被篡改或不是声谈官方发布",
            "读取更新清单失败：HTTP 404",
            "下载失败：HTTP 503",
            "更新包 SHA-256 校验失败，已丢弃下载文件",
            "更新包版本不一致：清单 38，安装包 37",
            "更新包不是声谈安装包",
        )
        for (message in messages) assertEquals(message, readableUpdateError(IOException(message)))
    }

    @Test
    fun sslFailureWrappedAsCauseIsAlsoMapped() {
        assertEquals(
            "与更新服务器的安全连接失败（TLS/证书校验未通过）",
            readableUpdateError(IOException("TLS handshake failed", SSLHandshakeException("PKIX path building failed"))),
        )
    }

    @Test
    fun unknownErrorsFallBackToBoundedTechnicalMessage() {
        assertEquals("weird internal failure", readableUpdateError(RuntimeException("weird internal failure")))
        assertEquals("IOException", readableUpdateError(IOException()))
        val long = readableUpdateError(RuntimeException("x".repeat(500)))
        assertEquals(200, long.length)
        assertTrue(long.all { it == 'x' })
    }
}
