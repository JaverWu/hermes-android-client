package com.hermes.chat.data.model

import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import java.nio.ByteBuffer
import android.provider.OpenableColumns
import com.hermes.chat.data.remote.Problem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Attachment(val name: String, val mime: String, val size: Long, val path: String) {
    override fun toString() = "Attachment(type=$mime)"
    fun dataUri(): String {
        val file = File(path)
        if (!mime.startsWith("image/") || !file.isFile || file.length() > MAX_BYTES) throw Problem("附件已失效或过大，请重新选择")
        val encoded = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
        return "data:$mime;base64,$encoded"
    }

    fun readText(): String {
        val file = File(path)
        if (!file.isFile) throw Problem("附件已失效，请重新添加")
        if (file.length() > TEXT_BYTES) throw Problem("请将文本文件缩短到 6 万字以内")
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.readBytes())).toString().removePrefix("\uFEFF")
        } catch (_: java.nio.charset.CharacterCodingException) { throw Problem("请使用 UTF-8 编码的文本文件") }
        if (text.indexOf('\u0000') >= 0 || text.isBlank()) throw Problem("不能读取空白或二进制文件")
        if (text.length > 60000) throw Problem("请将文本文件缩短到 6 万字以内")
        return text
    }

    private fun json() = JSONObject().put("name", name).put("mime", mime).put("size", size).put("path", path)
    fun owned(context: Context): Boolean = path.isNotBlank() &&
        File(path).canonicalFile.parentFile == directory(context).canonicalFile
    fun discard(context: Context) { if (owned(context)) File(path).delete() }

    companion object {
        // Leave room for base64, JSON and conversation history in the API Server's 10 MB request.
        const val MAX_BYTES = 6L * 1024 * 1024
        private const val TEXT_BYTES = 240_000L
        private val textExtensions = setOf("txt", "md", "markdown", "csv", "tsv", "json", "log", "xml", "html",
            "css", "js", "ts", "sql", "py", "kt", "java", "yaml", "yml", "toml", "ini", "srt", "vtt", "tex")
        private fun textType(name: String, mime: String) = mime.startsWith("text/") ||
            name.substringAfterLast('.', "").lowercase() in textExtensions

        /** Decode and re-encode the selected frame. No source EXIF location or device identifiers. */
        internal fun picture(input: File, dest: File, budget: Long) {
            val source = ImageDecoder.createSource(input)
            val bitmap = try {
                ImageDecoder.decodeBitmap(source) { decoder, meta, _ ->
                    val w = meta.size.width
                    val h = meta.size.height
                    val ratio = (2200f / maxOf(w, h)).coerceAtMost(1f)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSize((w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1))
                }
            } catch (_: Exception) { throw Problem("无法读取这张图片，请选择其他图片") }
            try {
                val rgb = if (bitmap.hasAlpha()) Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
                    .also { Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) } } else bitmap
                try {
                    for (quality in listOf(91, 80, 68)) {
                        val ok = dest.outputStream().use { rgb.compress(Bitmap.CompressFormat.JPEG, quality, it) }
                        if (ok && dest.length() in 1L..budget) return
                    }
                    throw Problem("图片压缩后仍超过限制，请减少附件")
                } finally { if (rgb !== bitmap) rgb.recycle() }
            } finally { bitmap.recycle() }
        }

        const val LIMIT = 6
        fun directory(context: Context) = File(context.filesDir, "attachments").apply { mkdirs() }

        fun listFromJson(json: String): List<Attachment> {
            if (json.isBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    Attachment(o.optString("name"), o.optString("mime", "application/octet-stream"),
                        o.optLong("size"), o.optString("path"))
                }
            }.getOrDefault(emptyList())
        }

        fun listToJson(list: List<Attachment>): String = if (list.isEmpty()) "" else
            JSONArray().apply { list.forEach { put(it.json()) } }.toString()

        fun copy(context: Context, uri: Uri, budget: Long): Attachment {
            if (uri.scheme != "content") throw Problem("请选择系统文件或照片")
            val cr = context.contentResolver
            val name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }?.filterNot(Char::isISOControl)?.take(160) ?: "附件"
            val type = cr.getType(uri)?.takeIf { it.matches(Regex("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+")) }
                ?: "application/octet-stream"
            val image = type.startsWith("image/")
            if (!image && !textType(name, type)) throw Problem("支持图片和 UTF-8 文本。PDF 或办公文档请先转成图片或文本")
            val output = File(directory(context), UUID.randomUUID().toString())
            val inputFile = if (image) File.createTempFile("hermes-image-", ".tmp", context.cacheDir) else output
            try {
                val stream = cr.openInputStream(uri) ?: throw Problem("无法读取该文件")
                stream.use { input ->
                    inputFile.outputStream().use { out ->
                        val buffer = ByteArray(16384)
                        var size = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            size += n
                            if (image && size > 32L * 1024 * 1024) throw Problem("单张原图不能超过 32 MB")
                            if (!image && size > TEXT_BYTES) throw Problem("请将文本文件缩短到 6 万字以内")
                            if (!image && size > budget) throw Problem("每条消息的附件合计不能超过 6 MB")
                            out.write(buffer, 0, n)
                        }
                        if (size == 0L) throw Problem("不能添加空文件")
                    }
                }
                if (image) picture(inputFile, output, budget)
                val item = Attachment(name, if (image) "image/jpeg" else "text/plain", output.length(), output.absolutePath)
                if (!image) item.readText()
                return item
            } catch (e: Exception) {
                output.delete()
                throw e
            } finally {
                if (image) inputFile.delete()
            }
        }
    }
}
