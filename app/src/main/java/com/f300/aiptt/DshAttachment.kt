package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** R161: one content-addressed raw object from the host DSH image attachment store. */
internal data class HostAttachment(
    val id: String,
    val bytes: Long,
    val modifiedAt: Long,
    val mediaType: String,
    val kind: String,
    val width: Int? = null,
    val height: Int? = null,
) {
    val isImage: Boolean get() = kind == "image" || mediaType.startsWith("image/")

    /** Safe extension used only for the local saved copy; host ids never influence a path. */
    val extension: String
        get() = when (mediaType) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            else -> "bin"
        }
}

internal data class HostAttachmentListResponse(
    val ok: Boolean,
    val total: Int = 0,
    val totalBytes: Long = 0L,
    val limit: Int = 0,
    val offset: Int = 0,
    val items: List<HostAttachment> = emptyList(),
    val errorCode: String = "",
    val errorMessage: String = "",
)

internal data class HostAttachmentDownload(
    val ok: Boolean,
    val bytes: ByteArray = ByteArray(0),
    val mediaType: String = "application/octet-stream",
    val errorCode: String = "",
    val errorMessage: String = "",
)

internal object DshAttachmentFormat {
    private val idPattern = Regex("^[0-9a-f]{64}$")
    private val dateFormat = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm", Locale.US) }

    fun isValidId(id: String): Boolean = idPattern.matches(id)

    fun typeLabel(attachment: HostAttachment): String = when (attachment.mediaType) {
        "image/png" -> "PNG 图片"
        "image/jpeg" -> "JPEG 图片"
        "image/gif" -> "GIF 图片"
        "image/webp" -> "WebP 图片"
        else -> "文件对象"
    }

    fun title(index: Int, attachment: HostAttachment): String =
        if (attachment.isImage) "图片 ${index + 1} · ${typeLabel(attachment)}" else "附件 ${index + 1} · ${typeLabel(attachment)}"

    fun detail(attachment: HostAttachment): String {
        val parts = mutableListOf<String>()
        val w = attachment.width
        val h = attachment.height
        if (w != null && h != null && w > 0 && h > 0) parts.add("${w}×${h}")
        parts.add(formatStorageBytes(attachment.bytes))
        val date = dateFormat.get()?.format(Date(attachment.modifiedAt)) ?: ""
        if (date.isNotBlank()) parts.add(date)
        return parts.joinToString(" · ")
    }

    fun fileStem(attachment: HostAttachment): String = "dsh-${attachment.id.take(12)}.${attachment.extension}"
}

internal object DshAttachmentJson {
    private fun clean(value: String?): String = value.orEmpty().trim()

    private fun nullableInt(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.optInt(key, -1)
        return if (value > 0) value else null
    }

    private fun parseItem(obj: JSONObject?): HostAttachment? {
        if (obj == null) return null
        val id = clean(obj.optString("id"))
        if (!DshAttachmentFormat.isValidId(id)) return null
        val bytes = obj.optLong("bytes", -1L)
        val modifiedAt = obj.optLong("modifiedAt", -1L)
        if (bytes < 0L || modifiedAt < 0L) return null
        val mediaType = clean(obj.optString("mediaType")).ifEmpty { "application/octet-stream" }
        val kind = clean(obj.optString("kind")).ifEmpty { if (mediaType.startsWith("image/")) "image" else "file" }
        return HostAttachment(
            id = id,
            bytes = bytes,
            modifiedAt = modifiedAt,
            mediaType = mediaType,
            kind = kind,
            width = nullableInt(obj, "width"),
            height = nullableInt(obj, "height"),
        )
    }

    private fun errorFrom(root: JSONObject): HostAttachmentListResponse {
        val error = root.optJSONObject("error")
        return HostAttachmentListResponse(
            ok = false,
            errorCode = clean(error?.optString("code")),
            errorMessage = clean(error?.optString("message")).ifEmpty {
                clean(root.optString("message")).ifEmpty { "DSH 未返回原因。" }
            },
        )
    }

    fun parseList(text: String): HostAttachmentListResponse = try {
        val root = JSONObject(text)
        if (root.optString("status") != "ok") {
            errorFrom(root)
        } else {
            val items = mutableListOf<HostAttachment>()
            val array: JSONArray = root.optJSONArray("items") ?: JSONArray()
            for (index in 0 until array.length()) parseItem(array.optJSONObject(index))?.let { items.add(it) }
            HostAttachmentListResponse(
                ok = true,
                total = root.optInt("total", items.size).coerceAtLeast(items.size),
                totalBytes = root.optLong("totalBytes", 0L).coerceAtLeast(0L),
                limit = root.optInt("limit", items.size).coerceAtLeast(0),
                offset = root.optInt("offset", 0).coerceAtLeast(0),
                items = items,
            )
        }
    } catch (_: Throwable) {
        HostAttachmentListResponse(ok = false, errorCode = "bad_response", errorMessage = "DSH 附件列表响应无法解析。")
    }

    fun errorResponse(text: String, fallbackCode: String, fallbackMessage: String): HostAttachmentListResponse = try {
        val parsed = errorFrom(JSONObject(text))
        parsed.copy(
            errorCode = parsed.errorCode.ifBlank { fallbackCode },
            errorMessage = parsed.errorMessage.takeUnless { it == "DSH 未返回原因。" }.orEmpty().ifBlank { fallbackMessage },
        )
    } catch (_: Throwable) {
        HostAttachmentListResponse(ok = false, errorCode = fallbackCode, errorMessage = fallbackMessage)
    }

    fun errorCodeFromBody(text: String): Pair<String, String> = try {
        val root = JSONObject(text)
        val err = errorFrom(root)
        err.errorCode to err.errorMessage
    } catch (_: Throwable) {
        "" to ""
    }
}
