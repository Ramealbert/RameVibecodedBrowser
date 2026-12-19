package com.example.carouselbrowser

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/*
 * DebugLog: a short log of what the browser does with pages, for finding problems that cannot be seen on the screen
 * (for example a check page that loops). It is off by default and is switched on in Settings. It records page starts and
 * finishes, redirects, errors, HTTP errors (with a few response headers), blocked requests and new windows, requests to
 * Cloudflare check addresses, the page's console warnings and errors, and the NAMES of cookies (never their values).
 * It holds the last 700 lines in memory only. "Copy the debug log" in Settings puts it on the clipboard.
 */
object DebugLog {
    @Volatile var enabled = false
    private val lines = ArrayDeque<String>()

    fun log(message: String) {
        if (!enabled) return
        val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        synchronized(lines) {
            lines.addLast("$stamp ${message.take(500)}")
            while (lines.size > 700) lines.removeFirst()
        }
    }

    fun size(): Int = synchronized(lines) { lines.size }
    fun text(): String = synchronized(lines) { lines.joinToString("\n") }
    fun clear() = synchronized(lines) { lines.clear() }
}
