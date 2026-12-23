package com.f300.aiptt

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** A one-time invite encoded in the QR displayed by an Agent. Secrets never go to logs/UI. */
internal data class AgentInvite(
    val agentId: String,
    val name: String,
    val serverName: String,
    val secretKey: String,
    val bindPort: Int,
    val fingerprint: String,
    val expiresAt: Long,
    val apiBasePath: String = "/v1",
    val frpsAddr: String = "",
    val frpsPort: Int = 0,
    val frpsToken: String = "",
    /** Per-device Bearer credential for the Agent HTTP API (never logged or shown in UI). */
    val apiToken: String = "",
    /**
     * Optional FRP TLS pinning (Round 121): a PEM CA bundle and the DNS name (SAN) frpc must
     * verify on the frps certificate. Both empty = legacy behaviour (TLS without certificate
     * verification against a pinned CA). Never logged or shown in UI.
     */
    val frpTlsCaPem: String = "",
    val frpTlsServerName: String = "",
) {
    fun frpSettings(): FrpClientSettings = FrpClientSettings(
        frpsAddr, frpsPort, frpsToken, true, "console",
        trustedCaPem = frpTlsCaPem, tlsServerName = frpTlsServerName,
    )
    fun boundAgent(): BoundFrpAgent = BoundFrpAgent(agentId, bindPort, serverName, secretKey)
}

/** Validation for optional FRP TLS pinning values carried in pairing invites and stored records. */
internal object FrpTlsPin {
    private const val MAX_CA_PEM_CHARS = 16_384
    private val SERVER_NAME = Regex("[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?")
    private val SAFE_PEM_CHARS = Regex("^[A-Za-z0-9+/=\\s-]+$")
    private val CERT_BLOCK = Regex("-----BEGIN CERTIFICATE-----\\s+[A-Za-z0-9+/=\\s]+?-----END CERTIFICATE-----")

    fun normalizeCaPem(value: String): String =
        value.replace("\r\n", "\n").replace('\r', '\n').trim()

    /** True only for a non-empty bundle made exclusively of one or more PEM CERTIFICATE blocks. */
    fun isValidCaPem(value: String): Boolean {
        val pem = normalizeCaPem(value)
        if (pem.isEmpty() || pem.length > MAX_CA_PEM_CHARS) return false
        if (!SAFE_PEM_CHARS.matches(pem)) return false
        val blocks = CERT_BLOCK.findAll(pem).toList()
        if (blocks.isEmpty()) return false
        return CERT_BLOCK.replace(pem, "").trim().isEmpty()
    }

    /** DNS hostname for frpc `transport.tls.serverName` (no scheme, port, spaces or ".."). */
    fun isValidServerName(value: String): Boolean {
        val name = value.trim()
        return name.isNotEmpty() && name.length <= 253 && SERVER_NAME.matches(name) && !name.contains("..")
    }

    fun isValidCaFilePath(path: String): Boolean = Regex("^/[A-Za-z0-9._/-]{1,240}$").matches(path) && !path.contains("..")
}

internal object AgentInviteCodec {
    private const val PREFIX = "f300://pair?"

    fun encode(invite: AgentInvite): String = PREFIX + buildList {
        add("v" to "1")
        add("agentId" to invite.agentId)
        add("name" to invite.name)
        add("serverName" to invite.serverName)
        add("secretKey" to invite.secretKey)
        add("bindPort" to invite.bindPort.toString())
        add("fingerprint" to invite.fingerprint)
        add("expiresAt" to invite.expiresAt.toString())
        add("apiBasePath" to invite.apiBasePath)
        add("frpsAddr" to invite.frpsAddr)
        add("frpsPort" to invite.frpsPort.toString())
        add("frpsToken" to invite.frpsToken)
        add("apiToken" to invite.apiToken)
        // Only emitted when pinning is configured, so legacy invite URIs stay byte-identical.
        if (invite.frpTlsCaPem.isNotBlank()) add("frpTlsCa" to invite.frpTlsCaPem)
        if (invite.frpTlsServerName.isNotBlank()) add("frpTlsServerName" to invite.frpTlsServerName)
    }.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    fun decode(raw: String, nowSeconds: Long): AgentInvite {
        require(raw.startsWith(PREFIX)) { "不是声谈 Agent 配对二维码" }
        val values = HashMap<String, String>()
        for (part in raw.removePrefix(PREFIX).split('&')) {
            val i = part.indexOf('=')
            if (i > 0) values[part.substring(0, i)] = URLDecoder.decode(part.substring(i + 1), "UTF-8")
        }
        require(values["v"] == "1") { "不支持的配对二维码版本" }
        val id = values["agentId"].orEmpty().trim()
        val server = values["serverName"].orEmpty().trim()
        val secret = values["secretKey"].orEmpty()
        val fingerprint = values["fingerprint"].orEmpty().trim()
        val port = values["bindPort"]?.toIntOrNull() ?: 0
        val expires = values["expiresAt"]?.toLongOrNull() ?: 0L
        require(id.matches(Regex("[A-Za-z0-9._-]{1,64}"))) { "Agent 编号无效" }
        require(server.matches(Regex("[A-Za-z0-9._-]{1,128}"))) { "frp serverName 无效" }
        require(secret.length >= 16) { "Agent 配对密钥无效" }
        require(port in 1024..65535) { "本地映射端口无效" }
        require(fingerprint.matches(Regex("[0-9A-Fa-f :\\-]{16,128}"))) { "Agent 指纹无效" }
        require(expires > nowSeconds) { "二维码已过期，请在 Agent 端刷新" }
        val path = values["apiBasePath"].orEmpty().ifBlank { "/v1" }
        require(path.startsWith("/")) { "API 路径无效" }
        val frpsAddr = values["frpsAddr"].orEmpty().trim()
        val frpsPort = values["frpsPort"]?.toIntOrNull() ?: 0
        val frpsToken = values["frpsToken"].orEmpty()
        val apiToken = values["apiToken"].orEmpty()
        require(frpsAddr.matches(Regex("[A-Za-z0-9.:-]{3,255}"))) { "frps 地址无效" }
        require(frpsPort in 1..65535) { "frps 端口无效" }
        require(frpsToken.length >= 8) { "frps 登录凭据无效" }
        require(apiToken.length >= 24) { "Agent 访问令牌无效" }
        val frpTlsCa = FrpTlsPin.normalizeCaPem(values["frpTlsCa"].orEmpty())
        val frpTlsServerName = values["frpTlsServerName"].orEmpty().trim()
        if (frpTlsCa.isNotEmpty() || frpTlsServerName.isNotEmpty()) {
            require(FrpTlsPin.isValidCaPem(frpTlsCa)) { "frp TLS CA 证书无效" }
            require(FrpTlsPin.isValidServerName(frpTlsServerName)) { "frp TLS serverName 无效" }
        }
        return AgentInvite(
            id, values["name"].orEmpty().ifBlank { id }, server, secret, port, fingerprint, expires, path,
            frpsAddr, frpsPort, frpsToken, apiToken, frpTlsCa, frpTlsServerName,
        )
    }
}

internal data class FrpClientSettings(
    val serverAddr: String,
    val serverPort: Int,
    val authToken: String,
    val tls: Boolean = true,
    val logPath: String = "console",
    /** Optional PEM CA bundle; when set, frpc verifies frps against it and [tlsServerName]. */
    val trustedCaPem: String = "",
    val tlsServerName: String = "",
)

internal data class BoundFrpAgent(
    val agentId: String,
    val bindPort: Int,
    val serverName: String,
    val secretKey: String,
)

/** Generates one frpc config for all bound Agents. F300 is always a visitor, never an open proxy. */
internal object FrpConfigBuilder {
    fun build(settings: FrpClientSettings, agents: List<BoundFrpAgent>, trustedCaFilePath: String = ""): String {
        require(settings.serverAddr.matches(Regex("[A-Za-z0-9.:-]+"))) { "frps 地址无效" }
        require(settings.serverPort in 1..65535) { "frps 端口无效" }
        require(settings.authToken.isNotBlank()) { "缺少 frps 登录凭据" }
        val caPem = FrpTlsPin.normalizeCaPem(settings.trustedCaPem)
        val tlsServerName = settings.tlsServerName.trim()
        if (caPem.isNotEmpty()) {
            require(settings.tls) { "frp TLS 证书固定需要启用 TLS" }
            require(FrpTlsPin.isValidCaPem(caPem)) { "frp TLS CA 证书无效" }
            require(FrpTlsPin.isValidServerName(tlsServerName)) { "frp TLS serverName 无效" }
            require(FrpTlsPin.isValidCaFilePath(trustedCaFilePath)) { "frp TLS CA 文件路径无效" }
        } else if (tlsServerName.isNotEmpty()) {
            require(settings.tls) { "frp TLS serverName 需要启用 TLS" }
            require(FrpTlsPin.isValidServerName(tlsServerName)) { "frp TLS serverName 无效" }
        }
        val ports = HashSet<Int>()
        val names = HashSet<String>()
        val visitors = agents.joinToString("\n\n") { a ->
            require(a.agentId.matches(Regex("[A-Za-z0-9._-]{1,64}"))) { "Agent 编号无效" }
            require(a.serverName.matches(Regex("[A-Za-z0-9._-]{1,128}"))) { "serverName 无效" }
            require(a.secretKey.length >= 16) { "Agent 密钥无效" }
            require(a.bindPort in 1024..65535 && ports.add(a.bindPort)) { "visitor 端口冲突" }
            require(names.add(a.serverName)) { "重复的 Agent 隧道" }
            """
            [[visitors]]
            name = "f300-${a.agentId}"
            type = "stcp"
            secretKey = "${toml(a.secretKey)}"
            bindAddr = "127.0.0.1"
            bindPort = ${a.bindPort}
            serverName = "${toml(a.serverName)}"
            """.trimIndent()
        }
        return buildString {
            appendLine("serverAddr = \"${toml(settings.serverAddr)}\"")
            appendLine("serverPort = ${settings.serverPort}")
            appendLine("auth.method = \"token\"")
            appendLine("auth.token = \"${toml(settings.authToken)}\"")
            appendLine("transport.tls.enable = ${settings.tls}")
            if (caPem.isNotEmpty()) {
                // Pin the frps certificate to our CA and DNS SAN: without this, transport.tls.enable
                // only encrypts the tunnel and any self-signed certificate would be accepted.
                appendLine("transport.tls.trustedCaFile = \"$trustedCaFilePath\"")
                appendLine("transport.tls.serverName = \"$tlsServerName\"")
            } else if (tlsServerName.isNotEmpty()) {
                appendLine("transport.tls.serverName = \"$tlsServerName\"")
            }
            appendLine("loginFailExit = false")
            appendLine("log.to = \"${toml(settings.logPath)}\"")
            appendLine("log.level = \"info\"")
            if (visitors.isNotBlank()) { appendLine(); appendLine(visitors) }
        }
    }

    private fun toml(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "")
}
