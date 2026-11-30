package com.example.carouselbrowser

/*
 * ReaderTranslate.kt: reader mode and translation.
 *
 * Reader mode extracts the readable text of the page in JavaScript and shows it in an overlay.
 * Translation works on the page text (page mode) or on the reader text (reader mode), with ML Kit on the
 * device or with DeepL over the network (needs the user's own API key).
 */

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Translates the reader page or a normal page piece by piece, on the device (ML Kit) or with DeepL (reader only). */
object ReaderTranslate {
    private val main = Handler(Looper.getMainLooper())

    // reader: only blocks that are not translated yet are collected, so this also works for text added later
    private val COLLECT_READER_JS = """
(function(){
 var h=document.getElementById('__rdr'),r=h&&h.shadowRoot&&h.shadowRoot.getElementById('__reader');
 if(!r)return '{"n":0,"t":[]}';
 var sel='h1,h2,h3,h4,h5,p,li,blockquote,pre,figcaption,td,th,div,section';
 var out=[],n=window.__tic||0;
 r.querySelectorAll(sel).forEach(function(e){
  if(e.querySelector(sel))return;
  if(e.__o!==undefined||e.hasAttribute('data-ti'))return;
  var t=(e.innerText||'').trim();if(!t)return;
  e.setAttribute('data-ti',n+out.length);out.push(t);
 });
 window.__tic=n+out.length;
 return JSON.stringify({n:n,t:out});
})();
"""

    // normal page: the text nodes that are on screen, nearest to the top of the screen first
    private val COLLECT_PAGE_JS = """
(function(){
 var skip={SCRIPT:1,STYLE:1,NOSCRIPT:1,TEXTAREA:1,CODE:1,PRE:1,INPUT:1,SELECT:1,OPTION:1,CANVAS:1};
 var P=window.__pn=window.__pn||[];
 var base=P.length,items=[];
 var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null);
 var n;
 while((n=w.nextNode())){
  var p=n.parentElement;if(!p||skip[p.tagName])continue;
  if(n.__o!==undefined||n.__ti!==undefined)continue;
  var t=n.nodeValue;if(!t||t.trim().length<2||!/\p{L}/u.test(t))continue;
  var r=document.createRange();r.selectNodeContents(n);var b=r.getBoundingClientRect();
  if(b.width===0&&b.height===0)continue;
  items.push({n:n,y:Math.abs(b.top)});
 }
 items.sort(function(a,b){return a.y-b.y;});
 items=items.slice(0,1500);
 var out=[];
 items.forEach(function(it,i){it.n.__ti=base+i;P.push(it.n);out.push(it.n.nodeValue.trim());});
 return JSON.stringify({n:base,t:out});
})();
"""

    // the original text of every translated block is kept on the element so the button can switch back
    private val RESTORE_READER_JS =
        "(function(){var h=document.getElementById('__rdr'),R=h&&h.shadowRoot;if(!R)return;R.querySelectorAll('[data-ti]').forEach(function(e){if(e.__o!==undefined){e.innerText=e.__o;e.__o=undefined;}e.removeAttribute('data-ti');});window.__tic=0;})();"
    private val RESTORE_PAGE_JS =
        "(function(){var P=window.__pn||[];P.forEach(function(n){if(n.__o!==undefined){n.nodeValue=n.__o;n.__o=undefined;}n.__ti=undefined;});window.__pn=[];})();"

    fun displayName(code: String): String =
        Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault()).replaceFirstChar { it.uppercase() }

    fun languages(): List<Pair<String, String>> =
        TranslateLanguage.getAllLanguages().map { it to displayName(it) }.sortedBy { it.second }

    fun defaultTarget(): String = TranslateLanguage.fromLanguageTag(Locale.getDefault().language) ?: TranslateLanguage.ENGLISH

    fun restore(wv: WebView, page: Boolean) {
        wv.evaluateJavascript(if (page) RESTORE_PAGE_JS else RESTORE_READER_JS, null)
    }

    private fun applyJs(wv: WebView, pairs: JSONArray, page: Boolean) {
        val js = if (page) {
            "(function(a){var P=window.__pn||[];a.forEach(function(p){var n=P[p[0]];if(!n)return;if(n.__o===undefined)n.__o=n.nodeValue;var m=n.__o.match(/^(\\s*)[\\s\\S]*?(\\s*)\$/);n.nodeValue=(m?m[1]:'')+p[1]+(m?m[2]:'');});})($pairs);"
        } else {
            "(function(a){var h=document.getElementById('__rdr'),R=h&&h.shadowRoot;if(!R)return;a.forEach(function(p){var e=R.querySelector('[data-ti=\"'+p[0]+'\"]');if(e){if(e.__o===undefined)e.__o=e.innerText;e.innerText=p[1];}});})($pairs);"
        }
        wv.evaluateJavascript(js, null)
    }

    fun translate(scope: CoroutineScope, wv: WebView, target: String, engine: String, key: String, page: Boolean, status: (String) -> Unit, done: (Boolean) -> Unit) {
        wv.evaluateJavascript(if (page) COLLECT_PAGE_JS else COLLECT_READER_JS) { raw ->
          try {
            var base = 0
            val blocks = runCatching {
                val inner = JSONTokener(raw).nextValue() as? String ?: "{}"
                val o = JSONObject(inner)
                base = o.optInt("n", 0)
                val arr = o.getJSONArray("t")
                List(arr.length()) { arr.getString(it) }
            }.getOrDefault(emptyList())
            if (blocks.isEmpty()) {
                status(if (page) "Nothing to translate on this page" else "Nothing to translate. Turn on reader mode first.")
                done(false)
                return@evaluateJavascript
            }
            if (engine == "deepl" && !page) {
                deepl(scope, wv, blocks, base, target, key, status, done)
                return@evaluateJavascript
            }
            LanguageIdentification.getClient().identifyLanguage(blocks.joinToString(" ").take(600))
                .addOnSuccessListener { tag ->
                    val src = TranslateLanguage.fromLanguageTag(tag)
                    if (src == null) { status("Could not detect the page language"); done(false); return@addOnSuccessListener }
                    if (src == target) { status("The page is already in that language"); done(false); return@addOnSuccessListener }
                    val translator = Translation.getClient(
                        TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(target).build()
                    )
                    status("Preparing translation…")
                    translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                        .addOnSuccessListener { runMlKit(wv, translator, blocks, base, page, status, done) }
                        .addOnFailureListener { status("Language download failed, check your connection"); translator.close(); done(false) }
                }
                .addOnFailureListener { status("Could not detect the page language"); done(false) }
          } catch (e: Throwable) {
            // whatever goes wrong while translating ends as a message, never as a crash
            status("Translation failed"); done(false)
          }
        }
    }

    private fun runMlKit(wv: WebView, translator: Translator, blocks: List<String>, base: Int, page: Boolean, status: (String) -> Unit, done: (Boolean) -> Unit) {
        var pending = JSONArray()
        var i = 0
        fun flush() {
            if (pending.length() == 0) return
            applyJs(wv, pending, page)
            pending = JSONArray()
        }
        fun next() {
            if (i >= blocks.size) {
                flush(); translator.close(); status("Translated"); done(true); return
            }
            val idx = i++
            val text = blocks[idx]
            if (text.isBlank()) { next(); return }
            translator.translate(text)
                .addOnSuccessListener { t ->
                    try {
                        pending.put(JSONArray().put(base + idx).put(t))
                        if (pending.length() >= 8) flush()
                        next()
                    } catch (e: Throwable) { runCatching { translator.close() }; status("Translation failed"); done(false) }
                }
                .addOnFailureListener { next() }
        }
        next()
    }

    /** ML Kit language codes -> DeepL target codes (null = DeepL cannot translate into it). */
    private fun deeplTarget(code: String): String? = when (code) {
        "en" -> "EN-US"
        "pt" -> "PT-BR"
        "zh" -> "ZH"
        "no" -> "NB"
        "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hu", "id", "it", "ja", "ko", "lt", "lv",
        "nl", "pl", "ro", "ru", "sk", "sl", "sv", "tr", "uk" -> code.uppercase()
        else -> null
    }

    private fun deepl(scope: CoroutineScope, wv: WebView, blocks: List<String>, base: Int, target: String, key: String, status: (String) -> Unit, done: (Boolean) -> Unit) {
        val dl = deeplTarget(target)
        if (dl == null) { status("DeepL does not support this language"); done(false); return }
        val host = if (key.trim().endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"
        status("Translating with DeepL…")
        // runs in the tab's scope: closing the tab (or unloading its page) cancels the rest of the translation
        scope.launch {
            var ok = true
            try {
                var i = 0
                while (i < blocks.size) {
                    val batch = ArrayList<String>()
                    val start = i
                    var chars = 0
                    while (i < blocks.size && batch.size < 40 && (batch.isEmpty() || chars + blocks[i].length < 30000)) {
                        batch.add(blocks[i].take(30000)); chars += batch.last().length; i++
                    }
                    val result = withContext(Dispatchers.IO) { deeplRequest(host, key.trim(), dl, batch) }
                    if (result.error != null) { status(result.error); ok = false; break }
                    val pairs = JSONArray()
                    result.texts.forEachIndexed { k, text -> pairs.put(JSONArray().put(base + start + k).put(text)) }
                    applyJs(wv, pairs, false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ok = false
                status("DeepL request failed, check your connection")
            }
            done(ok)
        }
    }

    private class DeeplResult(val texts: List<String>, val error: String?)

    /** One blocking request to DeepL; call it off the main thread. */
    private fun deeplRequest(host: String, key: String, targetLang: String, batch: List<String>): DeeplResult {
        val body = JSONObject().put("text", JSONArray(batch)).put("target_lang", targetLang)
        val conn = URL("https://$host/v2/translate").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Authorization", "DeepL-Auth-Key $key")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code != 200) {
                val msg = when (code) {
                    403 -> "DeepL rejected the API key"
                    456 -> "DeepL quota exceeded"
                    429 -> "DeepL: too many requests, try again in a moment"
                    else -> "DeepL error $code"
                }
                return DeeplResult(emptyList(), msg)
            }
            val res = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("translations")
            return DeeplResult(List(res.length()) { res.getJSONObject(it).getString("text") }, null)
        } finally {
            conn.disconnect()
        }
    }
}
