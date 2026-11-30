package com.example.carouselbrowser

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.text.Html
import java.io.File
import org.json.JSONObject

/** Reads data exported from Opera or other browsers: bookmark files, history databases and lists of links. */
object Importer {
    class Link(val title: String, val url: String)

    private val URL_RE = Regex("https?://[^\\s\"'<>\\u0000-\\u001f\\u007f-\\uffff]+")
    private val A_RE = Regex("<a\\s[^>]*?href\\s*=\\s*\"([^\"]+)\"[^>]*>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun read(ctx: Context, uri: Uri): ByteArray? =
        runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

    private fun decode(s: String): String = Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().trim()

    /** Every link found in any file: plain lists, HTML, JSON and even binary session files. */
    fun urls(bytes: ByteArray): List<String> = urlsFromText(String(bytes, Charsets.ISO_8859_1))

    fun urlsFromText(text: String): List<String> =
        URL_RE.findAll(text).map { it.value.trimEnd('.', ',', ')', ']', ';') }.toList()

    /** Bookmarks: an HTML export (Opera, Chrome, Firefox, Edge) or the Chromium/Opera "Bookmarks" JSON file. */
    fun bookmarks(bytes: ByteArray): List<Link> {
        val text = String(bytes, Charsets.UTF_8)
        val out = ArrayList<Link>()
        if (text.trimStart().startsWith("{")) {
            runCatching { collectJson(JSONObject(text), out) }
        } else {
            A_RE.findAll(text).forEach { m ->
                val url = decode(m.groupValues[1])
                if (url.startsWith("http")) out.add(Link(decode(m.groupValues[2]).ifBlank { url }, url))
            }
        }
        if (out.isEmpty()) urls(bytes).forEach { out.add(Link(it, it)) }
        return out
    }

    private fun collectJson(o: JSONObject, out: MutableList<Link>) {
        if (o.optString("type") == "url") {
            val u = o.optString("url")
            if (u.startsWith("http")) out.add(Link(o.optString("name").ifBlank { u }, u))
        }
        o.optJSONArray("children")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { collectJson(it, out) } }
        o.optJSONObject("roots")?.let { r -> r.keys().forEach { k -> r.optJSONObject(k)?.let { collectJson(it, out) } } }
    }

    /** History: the Chromium/Opera "History" database, or any file with links in it. */
    fun history(ctx: Context, bytes: ByteArray): List<HistoryItem> {
        val isDb = bytes.size > 16 && String(bytes, 0, 15, Charsets.ISO_8859_1) == "SQLite format 3"
        if (isDb) {
            val f = File(ctx.cacheDir, "import_history.db")
            val rows = runCatching {
                f.writeBytes(bytes)
                SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.rawQuery("SELECT url, title, last_visit_time FROM urls WHERE hidden=0 ORDER BY last_visit_time DESC LIMIT 3000", null).use { c ->
                        val list = ArrayList<HistoryItem>()
                        while (c.moveToNext()) {
                            val url = c.getString(0) ?: continue
                            if (!url.startsWith("http")) continue
                            val t = c.getLong(2) // microseconds since 1601
                            val ms = if (t > 0) t / 1000 - 11644473600000L else System.currentTimeMillis()
                            list.add(HistoryItem(c.getString(1)?.takeIf { it.isNotBlank() } ?: url, url, ms))
                        }
                        list
                    }
                }
            }.getOrNull()
            f.delete()
            if (rows != null) return rows
        }
        val now = System.currentTimeMillis()
        return urls(bytes).take(2000).mapIndexed { i, u -> HistoryItem(u, u, now - i) }
    }
}
