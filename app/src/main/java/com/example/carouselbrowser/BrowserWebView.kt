package com.example.carouselbrowser

import android.content.Context
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView
import org.json.JSONTokener

/*
 * BrowserWebView: a WebView with the browser's own menu for selected text.
 * The system menu keeps Copy, Cut, Paste, Select all and Share; the "Translate" entry, the system web search and the other apps'
 * text actions are left out, and a "Search" action is added that opens the selection as a search in a new tab.
 */
class BrowserWebView(context: Context) : WebView(context) {
    /**
     * The two objects through which a page can reach the browser (reader mode and media). A page, and any frame in it, can see
     * them, which a challenge page may count against a browser; so sites in compatibility mode get none. A change takes effect
     * on the next page load.
     */
    var readerBridge: Any? = null
    var mediaBridge: Any? = null
    private var bridgesOn = false

    fun setBridges(on: Boolean) {
        if (on == bridgesOn) return
        bridgesOn = on
        if (on) {
            readerBridge?.let { addJavascriptInterface(it, "__rbridge") }
            mediaBridge?.let { addJavascriptInterface(it, "__mbridge") }
        } else {
            removeJavascriptInterface("__rbridge")
            removeJavascriptInterface("__mbridge")
        }
    }

    /** The page's height and the visible height, in pixels, for the browser's own scroll bar. */
    fun scrollRangePx(): Int = computeVerticalScrollRange()
    fun scrollExtentPx(): Int = computeVerticalScrollExtent()

    /** Called with the selected text when "Search" is tapped. */
    var onSearchSelection: ((String) -> Unit)? = null

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
        if (callback == null) return super.startActionMode(callback, type)
        return super.startActionMode(OwnMenu(callback), type)
    }

    private inner class OwnMenu(private val base: ActionMode.Callback) : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = base.onCreateActionMode(mode, menu)

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val result = base.onPrepareActionMode(mode, menu)
            // leave out the system's extras: Translate and other smart actions, other apps' text actions, the system's web search.
            // Chromium puts them in groups and gives them resource names, which also works in any language of the phone.
            for (i in menu.size() - 1 downTo 0) {
                val item = menu.getItem(i)
                if (item.itemId == ID_SEARCH) continue
                val names = listOf(item.itemId, item.groupId).joinToString(" ") { id ->
                    runCatching { resources.getResourceEntryName(id) }.getOrDefault("").lowercase()
                }
                val title = item.title?.toString().orEmpty().lowercase()
                val extra = item.itemId == android.R.id.textAssist || item.intent != null ||
                    listOf("assist", "text_processing", "web_search", "websearch", "translate").any { it in names } ||
                    listOf("translat", "käännä", "web search").any { it in title }
                if (extra) menu.removeItem(item.itemId)
            }
            if (menu.findItem(ID_SEARCH) == null) {
                menu.add(Menu.NONE, ID_SEARCH, Menu.NONE, "Search").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            }
            return result
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            if (item.itemId != ID_SEARCH) return base.onActionItemClicked(mode, item)
            // the selection is read first and the menu closed afterwards: closing it clears the selection
            evaluateJavascript("window.getSelection().toString()") { raw ->
                val text = runCatching { JSONTokener(raw ?: "").nextValue() as? String }.getOrNull().orEmpty().trim()
                mode.finish()
                if (text.isNotEmpty()) onSearchSelection?.invoke(text)
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) = base.onDestroyActionMode(mode)

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            val b = base
            if (b is ActionMode.Callback2) b.onGetContentRect(mode, view, outRect) else super.onGetContentRect(mode, view, outRect)
        }
    }

    private companion object {
        const val ID_SEARCH = 0x5EA2C4
    }
}
