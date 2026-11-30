package com.example.carouselbrowser

import android.util.Base64
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File

/*
 * OfflineStore: saved copies of pages, so tabs can be opened and scrolled without a network connection.
 *
 * Each tab's page is saved as an MHTML file (WebView.saveWebArchive) after it has loaded. Offline, the saved file is
 * taken apart and every request of the page (the page itself, pictures, style sheets) is answered from it in
 * shouldInterceptRequest. The page therefore keeps its real address and its place in the tab's history.
 */
class OfflineStore(private val dir: File) {
    private class Part(val mime: String, val charset: String?, val bytes: ByteArray)

    /** Parsed copies, kept only while a tab is being shown from its copy. */
    private val parsed = object : LinkedHashMap<Long, Map<String, Part>>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Map<String, Part>>?) = size > 3 // a few at a time: they are large
    }

    init { dir.mkdirs() }

    fun file(id: Long) = File(dir, "$id.mht")
    fun has(id: Long) = file(id).length() > 0
    fun forget(id: Long) { synchronized(parsed) { parsed.remove(id) } }
    fun delete(id: Long) { forget(id); file(id).delete() }

    /** Keeps the newest copies only: at most [maxFiles] files and [maxBytes] bytes in total. */
    fun trim(maxFiles: Int = 80, maxBytes: Long = 250L * 1024 * 1024) {
        val files = (dir.listFiles() ?: return).filter { it.name.endsWith(".mht") }.sortedByDescending { it.lastModified() }
        var total = 0L
        files.forEachIndexed { i, f ->
            total += f.length()
            if (i >= maxFiles || total > maxBytes) f.delete()
        }
    }

    /** Deletes the copies of tabs that no longer exist. */
    fun keepOnly(ids: Set<Long>) {
        (dir.listFiles() ?: return).forEach { f ->
            val id = f.name.substringBefore('.').toLongOrNull()
            if (id == null || id !in ids) f.delete()
        }
    }

    /** The answer to a request from the saved copy of tab [id], or null if the copy has no such page or file. */
    fun serve(id: Long, url: String): WebResourceResponse? {
        val parts = synchronized(parsed) {
            parsed.getOrPut(id) { runCatching { parse(file(id)) }.getOrDefault(emptyMap()) }
        }
        val p = parts[url.substringBefore('#')] ?: return null
        return WebResourceResponse(p.mime, p.charset, 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(p.bytes))
    }

    // ---------- MHTML reading ----------

    private fun parse(f: File): Map<String, Part> {
        if (!f.exists()) return emptyMap()
        val text = String(f.readBytes(), Charsets.ISO_8859_1) // one char per byte; the binary parts are base64 or quoted-printable text
        val boundary = Regex("boundary=\"?([^\"\\s;]+)\"?").find(text.take(4000))?.groupValues?.get(1) ?: return emptyMap()
        val out = HashMap<String, Part>()
        val chunks = text.split("--$boundary")
        for (i in 1 until chunks.size) {
            var chunk = chunks[i]
            if (chunk.startsWith("--")) break // the closing marker
            chunk = chunk.trimStart('\r', '\n')
            val split = Regex("\r?\n\r?\n").find(chunk) ?: continue
            val head = chunk.substring(0, split.range.first).replace(Regex("\r?\n[ \t]+"), " ") // unfold wrapped header lines
            var body = chunk.substring(split.range.last + 1)
            body = body.removeSuffix("\n").removeSuffix("\r")
            val headers = head.lines().mapNotNull { l ->
                val c = l.indexOf(':')
                if (c > 0) l.substring(0, c).trim().lowercase() to l.substring(c + 1).trim() else null
            }.toMap()
            val location = headers["content-location"] ?: continue
            val type = headers["content-type"] ?: "application/octet-stream"
            val mime = type.substringBefore(';').trim().lowercase()
            val charset = Regex("charset=\"?([^\"\\s;]+)\"?", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)
            val bytes = when (headers["content-transfer-encoding"]?.lowercase()) {
                "base64" -> runCatching { Base64.decode(body, Base64.DEFAULT) }.getOrNull() ?: continue
                "quoted-printable" -> decodeQuotedPrintable(body)
                else -> body.toByteArray(Charsets.ISO_8859_1)
            }
            out.putIfAbsent(location.substringBefore('#'), Part(mime, charset ?: if (mime.startsWith("text/")) "utf-8" else null, bytes))
        }
        return out
    }

    private fun decodeQuotedPrintable(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '=' && i + 1 < s.length) {
                val n = s[i + 1]
                if (n == '\r' || n == '\n') { // soft line break
                    i += if (n == '\r' && i + 2 < s.length && s[i + 2] == '\n') 3 else 2
                    continue
                }
                val hex = if (i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
                if (hex != null) { out.write(hex); i += 3; continue }
            }
            out.write(c.code and 0xFF)
            i++
        }
        return out.toByteArray()
    }
}
