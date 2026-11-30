package com.example.carouselbrowser

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/** Small built-in blocker: known ad/tracker hosts are cut off before they load, and common ad slots are hidden. */
object AdBlock {
    val blocked = AtomicInteger(0)

    private val HOSTS = hashSetOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com", "google-analytics.com",
        "adnxs.com", "adsrvr.org", "taboola.com", "outbrain.com", "criteo.com", "criteo.net", "pubmatic.com",
        "rubiconproject.com", "openx.net", "amazon-adsystem.com", "scorecardresearch.com", "quantserve.com",
        "moatads.com", "adform.net", "smartadserver.com", "advertising.com", "yieldmo.com", "33across.com",
        "casalemedia.com", "indexww.com", "contextweb.com", "sharethrough.com", "teads.tv", "media.net",
        "bidswitch.net", "lijit.com", "sovrn.com", "adcolony.com", "applovin.com", "mopub.com", "inmobi.com",
        "chartboost.com", "vungle.com", "ironsrc.com", "popads.net", "popcash.net", "propellerads.com",
        "exoclick.com", "trafficjunky.net", "juicyads.com", "adsterra.com", "mgid.com", "revcontent.com",
        "zedo.com", "serving-sys.com", "2mdn.net", "adsafeprotected.com", "doubleverify.com", "krxd.net",
        "bluekai.com", "demdex.net", "everesttech.net", "2o7.net", "omtrdc.net", "adskeeper.com", "adroll.com",
        "rlcdn.com", "tapad.com", "bounceexchange.com",
        // more ad exchanges, video ad servers and native ad networks
        "adtelligent.com", "smaato.net", "gumgum.com", "triplelift.com", "kargo.com", "spotx.tv", "spotxchange.com",
        "springserve.com", "freewheel.tv", "fwmrm.net", "innovid.com", "tremorhub.com", "stickyadstv.com", "lkqd.net",
        "undertone.com", "conversantmedia.com", "adtech.de", "atwola.com", "pubmine.com", "mediavine.com", "adthrive.com",
        "cafemedia.com", "ezoic.net", "ads.pubmatic.com", "adsymptotic.com", "yandexadexchange.net", "an.yandex.ru",
        "googletagservices.com", "pagead2.googlesyndication.com", "tpc.googlesyndication.com", "adservice.google.com",
        "ad.doubleclick.net", "securepubads.g.doubleclick.net", "amazon-adsystem.com", "c.amazon-adsystem.com",
        "ads-twitter.com", "ads.linkedin.com", "snap.licdn.com", "ads.yahoo.com", "gemini.yahoo.com", "advertising.yahoo.com",
        "adnxs-simple.com", "yieldlab.net", "improvedigital.com", "richaudience.com", "rtbhouse.com", "smilewanted.com",
        "adscale.de", "appnexus.com", "mathtag.com", "turn.com", "bidtellect.com", "nativo.com", "nativeads.com",
        "zemanta.com", "ligatus.com", "plista.com", "adblade.com", "content.ad", "revcontent.com", "disqusads.com",
        // pop-up, pop-under and push-notification ad networks
        "hilltopads.net", "clickadu.com", "onclickads.net", "onclkds.com", "richpush.co", "pushground.com", "propellerclick.com",
        "adcash.com", "a-ads.com", "bidvertiser.com", "admaven.com", "yllix.com", "ero-advertising.com", "exosrv.com",
        "magsrv.com", "tsyndicate.com", "realsrv.com", "adtng.com", "trafficstars.com", "clickaine.com", "popunder.net",
        "popmyads.com", "pop-ads.net", "adk2.com", "adsco.re", "monetag.com", "pushwhy.com", "notifpush.com",
        "ad-maven.com", "adxpansion.com", "cpmstar.com", "ads2.contentabc.com", "trafficfactory.biz", "plugrush.com",
        "adspyglass.com", "mondiad.com", "tubecorporate.com", "bongacams.com", "stripchat.com"
    )

    /** Networks that only do pop-ups and redirects: loading one of them as a page is cancelled. */
    private val POP_HOSTS = hashSetOf(
        "popads.net", "popcash.net", "propellerads.com", "propellerclick.com", "exoclick.com", "exosrv.com", "magsrv.com",
        "adsterra.com", "hilltopads.net", "clickadu.com", "onclickads.net", "onclkds.com", "trafficjunky.net", "juicyads.com",
        "admaven.com", "ad-maven.com", "adcash.com", "yllix.com", "realsrv.com", "tsyndicate.com", "trafficstars.com",
        "popunder.net", "popmyads.com", "pop-ads.net", "monetag.com", "clickaine.com", "adk2.com", "adsco.re", "mondiad.com"
    )

    fun isPopHost(u: Uri): Boolean {
        var h = u.host?.lowercase() ?: return false
        while (true) {
            if (h in POP_HOSTS) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
        }
    }
    private val PATHS = listOf(
        "/pagead/", "/adserver/", "/adsbygoogle.js", "/adframe", "/ad-frame", "/popunder", "/pop-under", "/adsense/",
        "/ads/show", "/ads/banner", "/banner-ads/", "/prebid.js", "/prebid/", "/ads.js", "/advert.js", "/adblock-detect", "/doubleclick/"
    )

    fun isBlocked(u: Uri): Boolean {
        var h = u.host?.lowercase() ?: return false
        while (true) {
            if (h in HOSTS) return true
            val i = h.indexOf('.')
            if (i < 0) break
            h = h.substring(i + 1)
        }
        val p = u.path ?: return false
        return PATHS.any { p.contains(it) }
    }

    private val GIF = android.util.Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", android.util.Base64.DEFAULT)

    /** What a blocked request gets back: an empty file of the right kind, so scripts that wait for it keep going. */
    fun stub(u: Uri): WebResourceResponse {
        val p = (u.path ?: "").lowercase()
        return when {
            p.endsWith(".js") -> WebResourceResponse("application/javascript", "utf-8", ByteArrayInputStream("/* blocked */".toByteArray()))
            p.endsWith(".css") -> WebResourceResponse("text/css", "utf-8", ByteArrayInputStream(ByteArray(0)))
            p.endsWith(".gif") || p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg") || p.endsWith(".webp") ->
                WebResourceResponse("image/gif", null, ByteArrayInputStream(GIF))
            p.endsWith(".html") || p.endsWith("/") -> WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(ByteArray(0)))
            else -> WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }
    }

    val COSMETIC_JS = """
(function(){
 if(document.getElementById('__ab_style'))return;
 var s=document.createElement('style');s.id='__ab_style';
 s.textContent='ins.adsbygoogle,.adsbygoogle,[id^="google_ads"],[id^="div-gpt-ad"],iframe[src*="doubleclick.net"],iframe[src*="googlesyndication.com"],iframe[src*="adservice"],.ad-container,.ad-banner,.ad-slot,.advert,.advertisement,[class*="adsbox"],[data-ad-slot],[data-google-query-id],[id^="ad-slot"],[id^="adslot"],[class*="ad-wrapper"],[class*="adunit"],[id*="taboola"],[class*="taboola"],[id*="outbrain"],[class*="OUTBRAIN"],iframe[src*="adsterra"],iframe[src*="exoclick"],iframe[src*="propellerads"],ins[data-revive-zoneid]{display:none!important}';
 (document.head||document.documentElement).appendChild(s);
})();
"""
}
