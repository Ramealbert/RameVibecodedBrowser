package com.example.carouselbrowser

/*
 * BrowserState: everything the browser knows and does, apart from drawing.
 *
 *  - Data: tabs, tab groups, bookmarks, history, recently closed, settings, per-site exceptions.
 *  - WebView set-up: one WebView per tab (created lazily, unloaded when many are open), user agent, cookies,
 *    ad block, force dark (the WebView's own algorithmic darkening), invert page, zoom and viewport patches.
 *  - Private tabs: a separate WebView profile that is wiped when the last private tab goes.
 *  - Thumbnails and favicons: PixelCopy of the page, stored as small JPEGs on disk with memory caches.
 *  - Persistence: JSON in SharedPreferences, daily automatic backups, manual backup and restore.
 *  - Navigation rules: where new tabs open, what Back does, home page handling, popups.
 *
 * The UI (Pages.kt, Screens.kt) only reads this state and calls its functions.
 */

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.SystemClock
import android.view.View
import android.webkit.CookieManager
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class TabGroup(val id: Long, name: String, color: Color) {
    var name by mutableStateOf(name)
    var color by mutableStateOf(color)
}

object ThemeHolder {
    var accent by mutableStateOf(Color(0xFFE08A90))
}

sealed interface GroupDialog {
    data class New(val tabIds: List<Long>) : GroupDialog
    data class Rename(val id: Long) : GroupDialog
    data class Recolor(val id: Long) : GroupDialog
    data class ConfirmClose(val id: Long) : GroupDialog
}

class Tab(val id: Long, groupId: Long? = null) {
    var groupId by mutableStateOf(groupId)
    var title by mutableStateOf("New tab")
    var url by mutableStateOf("")
    var progress by mutableIntStateOf(100)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var reader by mutableStateOf(false)
    var translating by mutableStateOf(false)
    var translated by mutableStateOf(false)
    /** True while the tab is on the home page (the bookmarks screen). */
    val home: Boolean get() = url == HOME_URL
    var pendingUrl: String? = null // a page to open right after the home page entry of a new tab has been created
    var snapshotStale = false // the page has changed since its saved copy was made
    var offlineForced = false // the network failed: the page is being shown from its saved copy
    var fromCopy = false // the page that is loading was answered from the saved copy
    var cacheRetried = false // a page that failed with a cache error has been loaded afresh once
    val checkHits = ArrayList<Long>() // when this tab met a Cloudflare check page lately (main thread only)
    var checkSuggestedAt = 0L
    var painted by mutableStateOf(false)
    var pageTranslating by mutableStateOf(false)
    var pageTranslated by mutableStateOf(false)
    var favicon by mutableStateOf<Bitmap?>(null)
    var thumbnail by mutableStateOf<Bitmap?>(null)
    var webView: WebView? = null
    var openerId: Long? = null // the tab this one was opened from (a popup window, a link or a search): Back returns to it
    var linkOpened = false // opened by the user from a link or a search (closing it with Back can be undone)
    var popup = false // a window the page opened itself (e.g. Google sign-in)
    var isPrivate = false
    var createdAt = System.currentTimeMillis()
    var lastUsed = 0L
    var error by mutableStateOf<String?>(null)
    var darkHandler: ScriptHandler? = null
    var scrollY = 0

    /** Background work of this tab (a DeepL request). It is cancelled when the tab is closed or its page is unloaded. */
    private var work: Job = SupervisorJob()
    val scope: CoroutineScope get() {
        if (!work.isActive) work = SupervisorJob()
        return CoroutineScope(Dispatchers.Main.immediate + work)
    }
    fun cancelWork() { work.cancel(); translating = false; pageTranslating = false }
}

class ClosedTab(val title: String, val url: String)

/** One row in "Recently closed": a single tab, or a whole closed group (groupName != null). */
class Closed(val id: Long, val tabs: List<ClosedTab>, val groupName: String?, val groupColor: Int?, val fromGroupId: Long?)

class HistoryItem(val title: String, val url: String, val time: Long)

class Bookmark(val id: Long, val title: String, val url: String)

val ENGINES = listOf(
    "DuckDuckGo" to "https://duckduckgo.com/?q=%s",
    "Google" to "https://www.google.com/search?q=%s",
    "Bing" to "https://www.bing.com/search?q=%s",
    "Brave" to "https://search.brave.com/search?q=%s",
    "Startpage" to "https://www.startpage.com/do/search?q=%s",
    "Ecosia" to "https://www.ecosia.org/search?q=%s",
    "Yandex" to "https://yandex.com/search/?text=%s"
)


/** Private tabs close by themselves after this long. */
private const val PRIVATE_LIFETIME_MS = 24L * 60 * 60 * 1000

/**
 * Force dark: no inversion. Every element is looked at on its own: light backgrounds (also gradients such as fades)
 * are darkened, dark text (also gradient text) is lightened, dark logos on dark backgrounds are flipped; photos and
 * dark backgrounds stay. It runs at document start in every frame (shadow roots included). Styles are read in a
 * batch first and written afterwards, which keeps big pages fast. Pages that draw on a big canvas (games) are left alone.
 */
/**
 * Invert page: the whole web view is drawn with its colours inverted (hue kept) by a colour filter on the view itself,
 * which is much cheaper than a CSS filter on the page and so does not make fast scrolling lag behind.
 * The page only flips photos and video back. Per site; wins over force dark.
 */
/**
 * Desktop site: pages get a wide viewport (1280 px), so a page with a "width=device-width" tag still lays out as its desktop
 * version, not just as the phone version asked with another identity. The WebView then fits that width to the screen.
 */
private val DESKTOP_JS = """
(function(){
 var cfg=window.__deskCfg||{all:false,hosts:[]};
 var topHost=(function(){try{var a=location.ancestorOrigins;if(a&&a.length)return new URL(a[a.length-1]).hostname;}catch(e){}return location.hostname;})().replace(/^www\./,'');
 if(!(cfg.all||cfg.hosts.indexOf(topHost)>=0))return;
 // in every frame: the platform a page can read has to fit the desktop identity (a desktop identity on an ARM phone is
 // what the checks of challenge pages notice)
 try{ Object.defineProperty(Navigator.prototype,'platform',{get:function(){return 'Linux x86_64';},configurable:true}); }catch(e){}
 if(window.top!==window)return;
 var W='width=1280';
 // every viewport tag of the page gets the wide value (the last one wins, and pages add their own after ours)
 function fix(){
  var ms=document.querySelectorAll('meta[name=viewport i]');
  if(!ms.length){
   var h=document.head||document.documentElement; if(!h)return;
   var m=document.createElement('meta'); m.setAttribute('name','viewport'); m.setAttribute('content',W); h.appendChild(m);
   return;
  }
  for(var i=0;i<ms.length;i++){ if(ms[i].getAttribute('content')!==W) ms[i].setAttribute('content',W); }
 }
 fix();
 new MutationObserver(fix).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});
})();
"""

private val INVERT_JS = """
(function(){
 if(window.top!==window)return;
 var cfg=window.__invCfg||[];
 var topHost=location.hostname.replace(/^www\./,'');
 if(cfg.indexOf(topHost)<0||window.__inv)return;
 window.__inv=1;
 var st=document.createElement('style');st.id='__inv_style';
 st.textContent='img,video,canvas,picture,svg image,iframe,embed,object{filter:invert(1) hue-rotate(180deg)!important}';
 (document.head||document.documentElement).appendChild(st);
})();
"""

private val DARK_JS = """
(function(){
 if(window.__dk)return;
 var cfg=window.__dkCfg||{on:true,ex:[]};
 var topHost=(function(){try{var a=location.ancestorOrigins;if(a&&a.length)return new URL(a[a.length-1]).hostname;}catch(e){}return location.hostname;})().replace(/^www\./,'');
 if(!cfg.on||cfg.ex.indexOf(topHost)>=0)return;
 window.__dk=1;
 function boot(){
  var st=document.createElement('style');st.id='__dk_style';
  st.textContent=':root{color-scheme:dark}html{background-color:#000!important}';
  (document.head||document.documentElement).appendChild(st);
  var seen=new WeakSet(),obs=[],stopped=false;
  function rgb(s){var m=s&&s.match(/rgba?\(([^)]+)\)/);if(!m)return null;var p=m[1].split(/[ ,\/]+/).map(parseFloat);return{r:p[0],g:p[1],b:p[2],a:(p.length>3&&!isNaN(p[3]))?p[3]:1};}
  function hsl(c){var r=c.r/255,g=c.g/255,b=c.b/255,mx=Math.max(r,g,b),mn=Math.min(r,g,b),l=(mx+mn)/2,h=0,s=0,d=mx-mn;
   if(d>0){s=l>0.5?d/(2-mx-mn):d/(mx+mn);if(mx===r)h=(g-b)/d+(g<b?6:0);else if(mx===g)h=(b-r)/d+2;else h=(r-g)/d+4;h*=60;}
   return{h:h,s:s,l:l};}
  function h2(p,q,t){if(t<0)t+=1;if(t>1)t-=1;if(t<1/6)return p+(q-p)*6*t;if(t<1/2)return q;if(t<2/3)return p+(q-p)*(2/3-t)*6;return p;}
  function css(h,s,l,a){h/=360;var r,g,b;if(s===0){r=g=b=l;}else{var q=l<0.5?l*(1+s):l+s-l*s,p=2*l-q;r=h2(p,q,h+1/3);g=h2(p,q,h);b=h2(p,q,h-1/3);}
   return 'rgba('+Math.round(r*255)+','+Math.round(g*255)+','+Math.round(b*255)+','+a+')';}
  function darkBg(c){var h=hsl(c);if(h.l<=0.55)return null;return css(h.h,Math.min(h.s,0.6),h.l>0.96?0:Math.min(0.22,(1-h.l)*0.5+0.03),c.a);}
  function lighten(c){var h=hsl(c);return css(h.h,Math.min(h.s,0.75),Math.min(0.93,0.92-h.l*0.5),c.a);}
  var SKIP={SCRIPT:1,STYLE:1,NOSCRIPT:1,VIDEO:1,CANVAS:1,PICTURE:1,IFRAME:1,HEAD:1,META:1,LINK:1,TITLE:1};
  function bgLum(el){while(el){var b=rgb(getComputedStyle(el).backgroundColor);if(b&&b.a>0.5)return hsl(b).l;el=el.parentElement;}return 0;}
  function img(el){
   try{
    if(el.__dki)return;el.__dki=1;
    var w=el.naturalWidth,h=el.naturalHeight;
    if(!w||!h||w>600||h>300)return;
    var cv=document.createElement('canvas');cv.width=16;cv.height=16;
    var cx=cv.getContext('2d');cx.drawImage(el,0,0,16,16);
    var d=cx.getImageData(0,0,16,16).data,sum=0,n=0;
    for(var i=0;i<d.length;i+=4){if(d[i+3]>80){sum+=(0.2126*d[i]+0.7152*d[i+1]+0.0722*d[i+2])/255;n++;}}
    if(n>=8&&(256-n)/256>0.2&&sum/n<0.3&&bgLum(el)<0.35)el.style.setProperty('filter','invert(1) hue-rotate(180deg)','important');
   }catch(e){}
  }
  function stop(){stopped=true;obs.forEach(function(o){o.disconnect();});q=[];qi=0;}
  function read(el){
   if(seen.has(el)||el.id==='__rdr')return null;
   seen.add(el);
   if(el.shadowRoot)shadow(el.shadowRoot);
   var tag=el.tagName;
   if(tag==='CANVAS'){if(el.width*el.height>200000)stop();return null;}
   if(tag==='IMG')return{el:el,img:1};
   if(SKIP[tag])return null;
   var cs=getComputedStyle(el),r={el:el};
   var bg=rgb(cs.backgroundColor),bi=cs.backgroundImage;
   var hasUrl=bi&&bi.indexOf('url(')>=0,hasImg=bi&&bi!=='none';
   var clipText=(cs.webkitBackgroundClip==='text'||cs.backgroundClip==='text');
   if(bg&&bg.a>0.05){var nb=darkBg(bg);if(nb)r.bg=nb;}
   if(hasImg&&!hasUrl&&bi.indexOf('gradient(')>=0){
    var nbi=bi.replace(/rgba?\([^)]+\)/g,function(m){var c=rgb(m);if(!c)return m;if(clipText){return hsl(c).l<0.55?lighten(c):m;}return darkBg(c)||m;});
    if(nbi!==bi)r.bi=nbi;
   }
   var fg=rgb(cs.color);
   if(fg&&!hasUrl&&hsl(fg).l<0.55)r.color=lighten(fg);
   var tf=cs.webkitTextFillColor;
   if(tf&&tf!==cs.color){var t=rgb(tf);if(t&&t.a>0.05&&hsl(t).l<0.55)r.fill=lighten(t);}
   if(parseFloat(cs.borderTopWidth)>0){var bc=rgb(cs.borderTopColor);if(bc&&bc.a>0.05){var bl=hsl(bc);if(bl.l>0.7)r.border=css(bl.h,Math.min(bl.s,0.4),0.3,bc.a);}}
   if(el instanceof SVGElement){var fl=rgb(cs.fill);if(fl&&fl.a>0.05){var fh=hsl(fl);if(fh.l<0.45)r.svg=css(fh.h,Math.min(fh.s,0.75),0.85,fl.a);}}
   return r;
  }
  function write(r){
   var s=r.el.style;
   if(r.bg)s.setProperty('background-color',r.bg,'important');
   if(r.bi)s.setProperty('background-image',r.bi,'important');
   if(r.color)s.setProperty('color',r.color,'important');
   if(r.fill)s.setProperty('-webkit-text-fill-color',r.fill,'important');
   if(r.border)s.setProperty('border-color',r.border,'important');
   if(r.svg)s.setProperty('fill',r.svg,'important');
  }
  var q=[],qi=0,busy=false;
  function pump(){
   if(busy||stopped)return;busy=true;
   (function step(){
    if(stopped){busy=false;return;}
    var t0=performance.now(),batch=[];
    while(qi<q.length&&batch.length<300&&performance.now()-t0<8){var r=read(q[qi++]);if(r)batch.push(r);}
    for(var i=0;i<batch.length;i++){if(batch[i].img)img(batch[i].el);else write(batch[i]);}
    if(qi<q.length){setTimeout(step,0);}else{q=[];qi=0;busy=false;}
   })();
  }
  function add(root){
   if(stopped||root.nodeType!==1)return;
   q.push(root);
   var all=root.querySelectorAll('*');for(var i=0;i<all.length;i++)q.push(all[i]);
   pump();
  }
  function watch(target){
   var o=new MutationObserver(function(ms){
    if(stopped)return;
    ms.forEach(function(m){
     if(m.type==='childList'){m.addedNodes.forEach(add);}
     else if(m.type==='attributes'&&m.target.nodeType===1){seen.delete(m.target);q.push(m.target);pump();}
    });
   });
   o.observe(target,{childList:true,subtree:true,attributes:true,attributeFilter:['class']});
   obs.push(o);
  }
  function shadow(sr){
   if(sr.__dks)return;sr.__dks=1;
   var all=sr.querySelectorAll('*');for(var i=0;i<all.length;i++)q.push(all[i]);
   watch(sr);pump();
  }
  add(document.documentElement);
  watch(document.documentElement);
 }
 if(document.documentElement)boot();
 else new MutationObserver(function(m,o){if(document.documentElement){o.disconnect();boot();}}).observe(document,{childList:true});
})();
"""

/**
 * Reader mode: an overlay (in a shadow root, so the site's CSS cannot touch it) shows the main text blocks of the page.
 * The real page stays underneath, hidden. Near the end of the text the page is nudged to load more, and anything it
 * adds is appended to the reader.
 */
private val READER_JS = """
(function(){
 try{
 if(document.getElementById('__rdr'))return;
 var o=document.getElementById('__oled_style');if(o)o.remove();
 window.__oled=1;window.__ry0=window.scrollY||0;window.__rstop=0;window.__tic=0;window.__rready=0;
 var SEL='h1,h2,h3,h4,h5,p,li,blockquote,pre,figure,img,table';
 function pick(){
  var body=document.body;
  var art=body.querySelector('article,[role=article],main,[role=main]');
  var scores=new Map(),best=null,bs=0;
  body.querySelectorAll('p').forEach(function(p){
   var t=(p.textContent||'').trim();if(t.length<40)return;
   var s=1+Math.min(3,Math.floor(t.length/100)),n=p.parentElement;
   for(var d=0;n&&d<3;d++,n=n.parentElement){scores.set(n,(scores.get(n)||0)+s/(d+1));}
  });
  scores.forEach(function(v,k){if(v>bs){bs=v;best=k;}});
  return (art&&(art.textContent||'').length>500)?art:(best||body);
 }
 function clean(c){
  var cl=c.cloneNode(true);
  cl.querySelectorAll('script,style,noscript,nav,aside,form,iframe,button,svg,input,select,[role=navigation],[role=banner],[class*=comment],[class*=share],[class*=social],[class*=sidebar],[class*=advert],[class*=cookie],[hidden],[aria-hidden=true],[style*="display: none"],[style*="display:none"]').forEach(function(e){e.remove();});
  cl.querySelectorAll('img').forEach(function(i){var ds=i.getAttribute('data-src')||i.getAttribute('data-lazy-src');if(ds)i.src=ds;i.removeAttribute('srcset');i.removeAttribute('loading');});
  cl.querySelectorAll('[style]').forEach(function(e){e.removeAttribute('style');});
  return cl;
 }
 function blocks(cl){
  var out=[];
  cl.querySelectorAll(SEL).forEach(function(e){
   var p=e.parentElement;if(p&&p.closest(SEL))return;
   var tg=e.tagName;
   if(tg!=='IMG'&&tg!=='FIGURE'&&tg!=='TABLE'&&!(e.textContent||'').trim())return;
   out.push(e);
  });
  if(out.length<3){
   cl.querySelectorAll('div,section').forEach(function(e){
    if(e.querySelector('div,section,'+SEL))return;
    if((e.textContent||'').trim().length>20)out.push(e);
   });
  }
  return out;
 }
 function key(e){return e.tagName+(e.textContent||'').trim().slice(0,60);}
 var host=document.createElement('div');host.id='__rdr';
 host.setAttribute('style','position:fixed;top:0;left:0;right:0;bottom:0;z-index:2147483647;');
 var sr=host.attachShadow({mode:'open'});
 window.__rcss=function(d){
  var bg=d?'#000':'#fbfaf6',fg=d?'#e8e8e8':'#1c1c1c',ln=d?'#8ab4f8':'#1a5fb4';
  return [
   '#__scroll{position:absolute;top:0;left:0;right:0;bottom:0;overflow-y:auto;overscroll-behavior:contain;background:'+bg+'}',
   '#__reader{max-width:40rem;margin:0 auto;padding:24px 18px 96px;color:'+fg+';font:%FS%px/1.75 Georgia,serif;overflow-wrap:anywhere}',
   '#__reader *{max-width:100%!important;box-sizing:border-box;position:static!important;float:none!important;background:transparent!important;color:inherit!important;font-family:inherit!important;white-space:normal!important;text-overflow:clip!important;transform:none!important;-webkit-line-clamp:unset!important;overflow-wrap:anywhere}',
   '#__reader p,#__reader div,#__reader blockquote,#__reader figure,#__reader section{display:block!important;width:auto!important;min-width:0!important;height:auto!important;overflow:visible!important}',
   '#__reader span,#__reader a,#__reader em,#__reader strong,#__reader i,#__reader b,#__reader u,#__reader small,#__reader sup,#__reader sub{display:inline!important;width:auto!important}',
   '#__reader pre{white-space:pre-wrap!important;display:block!important;font-family:inherit!important}',
   '#__reader h1,#__reader h2,#__reader h3,#__reader h4,#__reader h5{line-height:1.3;margin:1.2em 0 .5em}',
   '#__reader h1{font-size:1.5em;margin-top:0}',
   '#__reader img{height:auto!important;border-radius:6px;margin:12px 0;display:block}',
   '#__reader a{color:'+ln+'!important}',
   '#__reader p{margin:0 0 1em}',
   '#__reader li{display:list-item!important;margin:0 0 .4em 1.2em;list-style:disc}',
   '#__reader table{display:block;overflow-x:auto;border-collapse:collapse}',
   '#__reader td,#__reader th{border:1px solid #666;padding:4px 8px}'
  ].join('');
 };
 sr.innerHTML='<style id="__rstyle"></style><div id="__scroll"><div id="__reader"></div></div>';
 sr.getElementById('__rstyle').textContent=window.__rcss(%D%);
 var R=sr.getElementById('__reader'),SC=sr.getElementById('__scroll');
 var shown=[];
 var hh=document.body.querySelector('h1');
 var h1=document.createElement('h1');h1.textContent=((hh&&hh.textContent)||document.title).trim();R.appendChild(h1);
 function refresh(){
  var bl=blocks(clean(pick())),keys=bl.map(key);
  var same=true,m=Math.min(shown.length,25);
  for(var i=0;i<m;i++){if(keys[i]!==shown[i]){same=false;break;}}
  if(!same||keys.length<shown.length){
   while(R.children.length>1)R.removeChild(R.lastChild);
   shown=[];
  }
  var added=0;
  for(var j=shown.length;j<bl.length;j++){R.appendChild(bl[j]);shown.push(keys[j]);added++;}
  if(added&&window.__rready&&window.__rbridge){try{window.__rbridge.updated();}catch(e){}}
  return added;
 }
 var busy=false,idle=0;
 function loadMore(){
  if(busy||window.__rstop)return;busy=true;
  var tries=0;
  (function step(){
   if(window.__rstop){busy=false;return;}
   window.scrollTo(0,Math.max(document.documentElement.scrollHeight,document.body.scrollHeight));
   setTimeout(function(){
    var add=refresh();
    if(add>0){busy=false;idle=0;return;}
    if(++tries<3){step();}else{busy=false;idle=Date.now();}
   },700);
  })();
 }
 SC.addEventListener('scroll',function(){
  if(SC.scrollTop+SC.clientHeight>SC.scrollHeight-SC.clientHeight*1.5&&Date.now()-idle>5000)loadMore();
 });
 var lastTop=0;
 SC.addEventListener('scroll',function(){var y=Math.round(SC.scrollTop);if(window.__rbridge){try{window.__rbridge.scrolledEx(y,lastTop,SC.scrollHeight,SC.clientHeight);}catch(e){}}lastTop=y;});
 refresh();window.__rready=1;
 var hide=document.createElement('style');hide.id='__rhide';hide.textContent='body{visibility:hidden!important}';
 (document.head||document.documentElement).appendChild(hide);
 document.documentElement.appendChild(host);
 var t=null;
 window.__rmo=new MutationObserver(function(){if(t)clearTimeout(t);t=setTimeout(function(){if(!window.__rstop)refresh();},800);});
 window.__rmo.observe(document.body,{childList:true,subtree:true});
 }catch(e){}
})();
"""

private val READER_THEME_JS =
    "(function(){var h=document.getElementById('__rdr'),s=h&&h.shadowRoot&&h.shadowRoot.getElementById('__rstyle');if(s&&window.__rcss)s.textContent=window.__rcss(%D%);})();"

private val READER_OFF_JS = """
(function(){
 window.__rstop=1;
 if(window.__rmo){window.__rmo.disconnect();window.__rmo=null;}
 var h=document.getElementById('__rdr');if(h)h.remove();
 var s=document.getElementById('__rhide');if(s)s.remove();
 window.__oled=0;window.__tic=0;
 window.scrollTo(0,window.__ry0||0);
})();
"""

/** Keeps pinch zoom possible: sites that forbid it (user-scalable=no) are patched, except games drawing on a big canvas. */
private val ZOOM_JS = """
(function(){
 if(window.__zoomfix)return;window.__zoomfix=1;
 function gameLike(){var cs=document.querySelectorAll('canvas');for(var i=0;i<cs.length;i++){if(cs[i].width*cs[i].height>200000)return true;}return false;}
 function fix(){
  if(gameLike())return;
  document.querySelectorAll('meta[name=viewport]').forEach(function(m){
   var c=m.getAttribute('content')||'';
   var n=c.replace(/user-scalable\s*=\s*[^,;\s]+/ig,'user-scalable=yes').replace(/maximum-scale\s*=\s*[^,;\s]+/ig,'maximum-scale=10');
   if(n!==c)m.setAttribute('content',n);
  });
 }
 fix();
 new MutationObserver(fix).observe(document.head||document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});
})();
"""

class LinkInfo(val url: String, val text: String, val tabId: Long)

/** What is needed to bring a closed tab (or group) back where it was. */
class UndoTab(val id: Long, val index: Int, val url: String, val title: String, val groupId: Long?, val priv: Boolean, val created: Long, val wasCurrent: Boolean)
class UndoGroup(val id: Long, val name: String, val color: Color)
class OpenedNotice(
    val tabId: Long, val text: String, val stamp: Long = System.nanoTime(),
    val actionLabel: String = "OPEN", val action: (() -> Unit)? = null, val durationMs: Long = 6000
)
class UndoInfo(val tabs: List<UndoTab>, val group: UndoGroup?, val closed: Closed?, val stamp: Long = System.nanoTime())

/**
 * The home page (bookmarks) is a real page in every tab's history: this address is answered locally with an empty page
 * (see shouldInterceptRequest) and the tab shows the bookmarks screen while it is the current page. Back, Forward and the
 * history menu therefore treat it like any other page.
 */
const val HOME_URL = "https://home.browser.local/"
private const val HOME_HOST = "home.browser.local"
private const val HOME_HTML = "<!doctype html><meta name=viewport content='width=device-width'><body style='background:#000'></body>"

/** The site of a link, without "www.", for grouping and per-site settings. */
fun hostOf(url: String): String = runCatching { Uri.parse(url).host.orEmpty().lowercase().removePrefix("www.") }.getOrDefault("")

private const val PRIVATE_PROFILE = "private"

class BrowserState(private val ctx: Context) {
    val tabs = mutableStateListOf<Tab>()
    val groups = mutableStateListOf<TabGroup>()
    val recent = mutableStateListOf<Closed>()
    val history = mutableStateListOf<HistoryItem>()
    val bookmarks = mutableStateListOf<Bookmark>()
    val popupSites = mutableStateListOf<String>()     // sites that may not open new tabs at all (pop-up ads)
    val adExceptions = mutableStateListOf<String>()   // sites where ad block is the opposite of the global setting
    val darkExceptions = mutableStateListOf<String>() // sites where force dark is the opposite of the global setting
    var faviconVersion by mutableIntStateOf(0)
    var linkMenu by mutableStateOf<LinkInfo?>(null)
    // the scroll bar drawn by the browser
    var sbY by mutableFloatStateOf(0f)
    var sbRange by mutableFloatStateOf(0f)
    var sbExtent by mutableFloatStateOf(0f)
    var sbStamp by mutableIntStateOf(0)
    var sbFast by mutableStateOf(false) // fast scrolling: the scroll bar turns into a handle that can be dragged
    var sbDragging = false
    private var lastScrollNs = 0L
    private var fastEvents = 0
    @Volatile private var zoomNs = 0L // when the page was last zoomed: zooming scrolls fast, but is not fast scrolling
    private val density = ctx.resources.displayMetrics.density
    var pageRect: android.graphics.Rect? = null // where the page area is in the window (for thumbnails of the new tab page)
    var orientationMode by mutableIntStateOf(0) // 0 follow system, 1 sensor, 2 portrait, 3 landscape, 4 the browser's own rotation button
    var customView: View? = null
    var customCb: WebChromeClient.CustomViewCallback? = null
    private var prevFullscreen = false
    val invertSites = mutableStateListOf<String>() // sites shown with all colours reversed (beats force dark)
    val compatSites = mutableStateListOf<String>() // sites with nothing injected or blocked
    var undoInfo by mutableStateOf<UndoInfo?>(null)
    var bottomBarPx by mutableIntStateOf(0) // height of the bottom bar, so the undo notice sits above it
    val selection = mutableStateListOf<Long>()
    var currentId by mutableLongStateOf(-1L)
    var switcherOpen by mutableStateOf(false)
    var settingsOpen by mutableStateOf(false)
    var openGroup by mutableStateOf<Long?>(null)
    var landOnGroup by mutableStateOf<Long?>(null)
    var historyOpen by mutableStateOf(false)
    var importOpen by mutableStateOf(false)
    var menuUp = false // a menu is open in the tab view: card taps only close it
    var closeMenus: (() -> Unit)? = null
    var groupDialog by mutableStateOf<GroupDialog?>(null)

    // settings
    var oled by mutableStateOf(true)
    var accent: Color
        get() = ThemeHolder.accent
        set(v) { ThemeHolder.accent = v }
    var forceDark by mutableStateOf(true)
    var engineName by mutableStateOf("DuckDuckGo")
    var engineUrl by mutableStateOf(ENGINES[0].second)
    var javascript by mutableStateOf(true)
    var blockThirdParty by mutableStateOf(false)
    var debugLog by mutableStateOf(false) // records what the browser does with pages (see DebugLog); off by default
    var desktopSite by mutableStateOf(false) // desktop version for all sites
    val desktopSites = mutableStateListOf<String>() // desktop version for these sites only
    fun desktopFor(host: String) = desktopSite || host in desktopSites
    var textZoom by mutableIntStateOf(100)
    var readerFont by mutableIntStateOf(19)
    var readerDark by mutableStateOf(true)
    var scrollSens by mutableIntStateOf(100)
    var adBlock by mutableStateOf(true)
    var translateTarget by mutableStateOf("")
    var fullscreen by mutableStateOf(false)
    var swipeInertia by mutableIntStateOf(25)
    var translateEngine by mutableStateOf("mlkit")
    var deeplKey by mutableStateOf("")
    private var barToggledAt = 0L

    private var seq = 1L
    private val prefs = ctx.getSharedPreferences("browser", Context.MODE_PRIVATE)
    private val thumbDir = File(ctx.filesDir, "thumbs").apply { mkdirs() }
    private val stateDir = File(ctx.filesDir, "webstate").apply { mkdirs() }
    private val offline = OfflineStore(File(ctx.filesDir, "offline"))
    private val palette = listOf(
        Color(0xFF69D8A0), Color(0xFFE57373), Color(0xFF64B5F6),
        Color(0xFFFFB74D), Color(0xFFBA68C8), Color(0xFF4DB6AC)
    )

    val current: Tab? get() = tabs.firstOrNull { it.id == currentId }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    // ---------- media from pages in the phone's media controls ----------

    /** Set by the activity: asks for the notification permission (Android 13 and later). */
    var askNotificationPermission: (() -> Unit)? = null

    private val mediaPlayback: MediaPlayback by lazy {
        MediaPlayback(ctx) { id, cmd ->
            tabs.firstOrNull { it.id == id }?.webView
                ?.evaluateJavascript("window.__mediaControl&&window.__mediaControl('" + cmd + "')", null)
        }.also { it.askNotificationPermission = { askNotificationPermission?.invoke() } }
    }

    private fun onMedia(t: Tab, playing: Boolean, title: String, artist: String, art: String, pos: Double, dur: Double, caps: Int) {
        if (t.isPrivate) return // what a private tab plays is not shown on the lock screen
        val icon = runCatching { BitmapFactory.decodeFile(faviconFile(hostOf(t.url)).path) }.getOrNull()
        mediaPlayback.update(t.id, playing, title.ifBlank { t.title }, artist, art, pos, dur, caps, icon)
    }

    private fun stopMediaOf(t: Tab) {
        MediaHub.playback?.let { if (it.tabId == t.id) it.stop() }
    }

    // ---------- history and offline copies of tabs ----------

    private fun webStateFile(id: Long) = File(stateDir, "$id.bin")

    /** A tab's back/forward history (and scroll position) is saved to a file, so it survives closing the app and unloading the tab. */
    private fun saveWebState(t: Tab) {
        val wv = t.webView ?: return
        if (t.isPrivate || t.pendingUrl != null) return
        runCatching {
            val b = Bundle()
            if (wv.saveState(b) == null) return
            val p = Parcel.obtain()
            try { p.writeBundle(b); webStateFile(t.id).writeBytes(p.marshall()) } finally { p.recycle() }
        }
    }

    private fun readWebState(t: Tab): Bundle? {
        val f = webStateFile(t.id)
        if (!f.exists()) return null
        return runCatching {
            val bytes = f.readBytes()
            val p = Parcel.obtain()
            try { p.unmarshall(bytes, 0, bytes.size); p.setDataPosition(0); p.readBundle(BrowserState::class.java.classLoader) } finally { p.recycle() }
        }.getOrNull()
    }

    private var lastPopupToast = 0L
    @Volatile private var netChecked = 0L
    @Volatile private var netUp = true

    /** Whether the phone has a network connection (looked up at most every 1.5 s). */
    fun isOnline(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - netChecked > 1500) {
            netChecked = now
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            netUp = cm?.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
        return netUp
    }

    /** Saves a copy of the page for offline use. Only while online, and not for private tabs, the reader view or error pages. */
    private fun snapshot(t: Tab) {
        val wv = t.webView ?: return
        val url = t.url
        if (t.isPrivate || t.home || t.reader || t.error != null || !t.painted || t.offlineForced || t.fromCopy) return
        if (!(url.startsWith("http://") || url.startsWith("https://")) || !isOnline()) return
        val target = offline.file(t.id)
        val tmp = File(target.path + ".tmp")
        wv.saveWebArchive(tmp.path, false) { saved ->
            if (saved != null && tmp.length() in 1..15_000_000L) {
                target.delete(); tmp.renameTo(target); offline.forget(t.id); t.snapshotStale = false
                offline.trim()
            } else tmp.delete()
        }
    }

    /** How many tabs may keep their page in memory: more on phones with more RAM. */
    private val maxLoadedTabs: Int by lazy {
        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
        val info = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val gb = info.totalMem / (1024.0 * 1024 * 1024)
        when {
            am?.isLowRamDevice == true -> 3
            gb >= 11 -> 12
            gb >= 7 -> 9
            gb >= 5 -> 7
            else -> 5
        }
    }

    // ---------- tabs & groups ----------
    fun newTab(url: String = "", groupId: Long? = null, after: Tab? = null, priv: Boolean = false): Tab {
        val t = Tab(seq++, groupId)
        t.isPrivate = priv
        val cur = after ?: current // the new tab goes to the right of this one
        // the new tab opens to the right of the current one (or of its group)
        val at = when {
            cur == null -> tabs.size
            groupId != null ->
                if (cur.groupId == groupId) tabs.indexOf(cur) + 1
                else (tabs.indexOfLast { it.groupId == groupId }.takeIf { it >= 0 } ?: tabs.lastIndex) + 1
            cur.groupId != null -> tabs.indexOfLast { it.groupId == cur.groupId } + 1
            else -> tabs.indexOf(cur) + 1
        }
        tabs.add(at.coerceIn(0, tabs.size), t)
        currentId = t.id
        if (url.isNotBlank()) load(t, url, markHome = false) // a tab that starts with a page has no home page behind it
        return t
    }

    /** Set by the tab view: makes the cards after a closing card slide in to its place. */
    var closingHook: ((Long) -> Unit)? = null

    /** Where the title of each card is on the screen: holding a title reads it, holding anywhere else picks the card up. */
    val titleRects = HashMap<Long, androidx.compose.ui.geometry.Rect>()

    fun closeTabSliding(t: Tab) {
        closingHook?.invoke(t.id)
        closeTab(t)
    }

    fun closeTab(t: Tab, record: Boolean = true, undo: Boolean = true) {
        val i = tabs.indexOf(t)
        if (i < 0) return
        val snap = UndoTab(t.id, i, t.url, t.title, t.groupId, t.isPrivate, t.createdAt, t.id == currentId)
        val entry = if (record && !t.isPrivate && t.url.isNotBlank() && !t.home)
            Closed(seq++, listOf(ClosedTab(t.title.ifBlank { t.url }, t.url)), null, null, t.groupId).also { pushClosed(it) }
        else null
        if (record && undo) undoInfo = UndoInfo(listOf(snap), null, entry)
        tabs.remove(t)
        stopMediaOf(t)
        t.cancelWork()
        t.webView?.destroy()
        t.webView = null
        thumbFile(t.id).delete()
        webStateFile(t.id).delete()
        offline.delete(t.id)
        thumbCache.remove(t.id)
        if (t.isPrivate && tabs.none { it.isPrivate }) wipePrivateProfile()
        if (tabs.isEmpty()) newTab()
        else if (currentId == t.id) currentId = tabs[minOf(i, tabs.lastIndex)].id
    }

    fun closeGroup(id: Long) {
        val g = groups.firstOrNull { it.id == id } ?: return
        val ts = tabs.filter { it.groupId == id }
        val snaps = ts.map { UndoTab(it.id, tabs.indexOf(it), it.url, it.title, it.groupId, it.isPrivate, it.createdAt, it.id == currentId) }
        val withUrl = ts.filter { it.url.isNotBlank() && !it.home && !it.isPrivate }
        val entry = if (withUrl.isNotEmpty())
            Closed(seq++, withUrl.map { ClosedTab(it.title.ifBlank { it.url }, it.url) }, g.name, g.color.toArgb(), null).also { pushClosed(it) }
        else null
        ts.forEach { closeTab(it, record = false, undo = false) }
        groups.removeAll { it.id == id }
        undoInfo = UndoInfo(snaps, UndoGroup(g.id, g.name, g.color), entry)
    }

    fun newGroup(name: String): TabGroup {
        val g = TabGroup(seq++, name.ifBlank { "Group ${groups.size + 1}" }, palette[groups.size % palette.size])
        groups.add(g)
        return g
    }

    fun deleteGroup(id: Long) {
        tabs.filter { it.groupId == id }.forEach { it.groupId = null }
        groups.removeAll { it.id == id }
    }

    // ---------- recently closed ----------
    private fun pushClosed(c: Closed) {
        recent.add(0, c)
        // keep the last 100 closed tabs and the last 3 closed groups
        var tabsKept = 0
        var groupsKept = 0
        val keep = ArrayList<Closed>()
        for (r in recent) {
            if (r.groupName != null) { if (groupsKept < 3) { keep.add(r); groupsKept++ } }
            else if (tabsKept < 100) { keep.add(r); tabsKept++ }
        }
        if (keep.size != recent.size) { recent.clear(); recent.addAll(keep) }
    }

    private fun addRestored(ct: ClosedTab, gid: Long?) {
        val t = Tab(seq++, gid).apply { url = ct.url; title = ct.title }
        tabs.add(t)
        currentId = t.id
    }

    fun restore(c: Closed) {
        if (c.groupName != null) {
            val g = TabGroup(seq++, c.groupName, Color(c.groupColor ?: 0xFF69D8A0.toInt()))
            groups.add(g)
            c.tabs.forEach { addRestored(it, g.id) }
        } else {
            val gid = c.fromGroupId?.takeIf { id -> groups.any { it.id == id } }
            addRestored(c.tabs[0], gid)
        }
        recent.remove(c)
    }

    fun restoreChild(c: Closed, index: Int) {
        val ct = c.tabs.getOrNull(index) ?: return
        addRestored(ct, null)
        val rest = c.tabs.filterIndexed { i, _ -> i != index }
        val pos = recent.indexOf(c)
        if (pos >= 0) {
            if (rest.isEmpty()) recent.removeAt(pos)
            else recent[pos] = Closed(c.id, rest, c.groupName, c.groupColor, c.fromGroupId)
        }
    }

    // ---------- ordering, selection, history ----------
    /** Moves [t] directly before/after the tabs in [ref] (keeps its own group). */
    fun moveTabNextTo(t: Tab, ref: List<Tab>, after: Boolean) {
        val sorted = ref.filter { it !== t }.sortedBy { tabs.indexOf(it) }
        val anchor = (if (after) sorted.lastOrNull() else sorted.firstOrNull()) ?: return
        tabs.remove(t)
        val i = tabs.indexOf(anchor)
        tabs.add(if (after) i + 1 else i, t)
    }

    fun moveSelectedTo(groupId: Long?) {
        tabs.filter { it.id in selection }.forEach { it.groupId = groupId }
        selection.clear()
    }

    fun closeSelected() {
        val ts = selection.toList().mapNotNull { id -> tabs.firstOrNull { it.id == id } }
        val snaps = ts.map { UndoTab(it.id, tabs.indexOf(it), it.url, it.title, it.groupId, it.isPrivate, it.createdAt, it.id == currentId) }
        ts.forEach { closeTab(it, record = true, undo = false) }
        selection.clear()
        if (snaps.isNotEmpty()) undoInfo = UndoInfo(snaps, null, null)
    }

    var skipLandSlide = false

    fun finishCollapse() {
        skipLandSlide = true // the folding already happened, the closed view appears as it is
        landOnGroup = openGroup
        openGroup = null
    }

    fun recordVisit(title: String?, url: String?) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://")) || url.startsWith(HOME_URL)) return
        val ttl = title?.takeIf { it.isNotBlank() } ?: url
        val now = System.currentTimeMillis()
        if (history.firstOrNull()?.url == url) { history[0] = HistoryItem(ttl, url, now); return }
        history.removeAll { it.url == url }
        history.add(0, HistoryItem(ttl, url, now))
        while (history.size > 2000) history.removeAt(history.lastIndex)
    }

    // ---------- import ----------
    fun importBookmarks(list: List<Importer.Link>, skipDuplicates: Boolean): Int {
        var n = 0
        for (l in list.take(5000)) {
            if (skipDuplicates) {
                val before = bookmarks.size
                addBookmark(l.title, l.url)
                if (bookmarks.size > before) n++
            } else {
                bookmarks.add(Bookmark(seq++, l.title.ifBlank { Uri.parse(l.url).host ?: l.url }, l.url))
                n++
            }
        }
        return n
    }

    fun importHistory(list: List<HistoryItem>): Int {
        val known = history.map { it.url }.toHashSet()
        var n = 0
        val merged = ArrayList<HistoryItem>(history)
        for (h in list) if (known.add(h.url)) { merged.add(h); n++ }
        val sorted = merged.sortedByDescending { it.time }.take(2000)
        history.clear()
        history.addAll(sorted)
        return n
    }

    /** Opens the links as tabs at the end of the list (optionally in a new group) without leaving the current tab. */
    fun importTabs(urls: List<String>, groupName: String?, skipDuplicates: Boolean): Int {
        val seen = if (skipDuplicates) tabs.map { it.url }.toHashSet() else HashSet<String>()
        val list = ArrayList<String>()
        for (u in urls) if (!skipDuplicates || seen.add(u)) list.add(u)
        val capped = list.take(5000)
        if (capped.isEmpty()) return 0
        val gid = groupName?.let { newGroup(it).id }
        for (u in capped) tabs.add(Tab(seq++, gid).apply { url = u; title = u })
        return capped.size
    }

    // ---------- bookmarks ----------
    private fun normUrl(u: String): String =
        u.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }

    fun addBookmark(title: String, url: String) {
        val u = normUrl(url)
        if (bookmarks.any { it.url == u }) return
        bookmarks.add(Bookmark(seq++, title.ifBlank { Uri.parse(u).host ?: u }, u))
    }

    fun updateBookmark(id: Long, title: String, url: String) {
        val i = bookmarks.indexOfFirst { it.id == id }
        if (i < 0) return
        val u = normUrl(url)
        bookmarks[i] = Bookmark(id, title.ifBlank { Uri.parse(u).host ?: u }, u)
    }

    fun removeBookmark(id: Long) { bookmarks.removeAll { it.id == id } }

    // ---------- thumbnails ----------
    private fun thumbFile(id: Long) = File(thumbDir, "$id.jpg")

    private val thumbCache = object : android.util.LruCache<Long, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }

    fun cachedThumb(id: Long): Bitmap? = thumbCache.get(id)

    fun loadThumb(id: Long): Bitmap? = thumbCache.get(id)
        ?: thumbFile(id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }?.also { thumbCache.put(id, it) }

    // small previews (strip, group grids) are decoded at quarter size: much cheaper and enough for their size
    private val smallCache = object : android.util.LruCache<Long, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }

    fun cachedSmall(id: Long): Bitmap? = thumbCache.get(id) ?: smallCache.get(id)

    fun loadSmall(id: Long): Bitmap? = thumbCache.get(id) ?: smallCache.get(id)
        ?: thumbFile(id).takeIf { it.exists() }
            ?.let { BitmapFactory.decodeFile(it.path, BitmapFactory.Options().apply { inSampleSize = 4 }) }
            ?.also { smallCache.put(id, it) }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Decodes previews in the background right after launch so the tab view does not have to do it while you scroll. */
    fun warmThumbs() {
        val cur = tabs.indexOfFirst { it.id == currentId }
        val order = tabs.mapIndexed { i, t -> t.id to abs(i - cur) }.sortedBy { it.second }.map { it.first }
        ioScope.launch {
            order.forEach { loadSmall(it) }
            order.take(16).forEach { loadThumb(it) }
        }
    }

    fun openSwitcher() {
        menuUp = false
        val cur = current
        var opened = false
        fun open() {
            if (opened) return
            opened = true
            openGroup = cur?.groupId // open on the group you came from
            landOnGroup = null
            selection.clear()
            switcherOpen = true
        }
        if (cur == null) {
            open()
        } else {
            capture(cur) { open() }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ open() }, 250) // never wait long
        }
    }

    fun captureCurrent() { current?.let { capture(it) {} } }

    /** Takes a picture of what the page shows right now (also when scrolled down) by copying it from the window. */
    private fun capture(t: Tab, done: () -> Unit) {
        val wv = t.webView
        val window = (ctx as? android.app.Activity)?.window
        val homeLike = t.url.isEmpty() || t.home
        val rect: android.graphics.Rect? = when {
            window == null -> null
            homeLike -> pageRect // the new tab page (bookmarks) is Compose UI, not a WebView
            wv != null && wv.width > 0 && wv.height > 0 && wv.isShown -> {
                val loc = IntArray(2)
                wv.getLocationInWindow(loc)
                val full = android.graphics.Rect(loc[0], loc[1], loc[0] + wv.width, loc[1] + wv.height)
                // while the address bar is hidden the view reaches past the visible page: keep only what is shown
                pageRect?.let { pr -> if (full.intersect(pr)) full else pr } ?: full
            }
            else -> null
        }
        if (window == null || rect == null || rect.width() < 2 || rect.height() < 2 || t.id != currentId) { done(); return }
        val bmp = Bitmap.createBitmap(rect.width() / 2, rect.height() / 2, Bitmap.Config.ARGB_8888)
        try {
            android.view.PixelCopy.request(window, rect, bmp, { result ->
                if (result == android.view.PixelCopy.SUCCESS) {
                    t.thumbnail = bmp
                    thumbCache.put(t.id, bmp)
                    if (!t.isPrivate) ioScope.launch {
                        runCatching { FileOutputStream(thumbFile(t.id)).use { bmp.compress(Bitmap.CompressFormat.JPEG, 70, it) } }
                    }
                }
                done()
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (e: Exception) {
            done()
        }
    }

    // ---------- saving ----------
    // ---------- links, extra tabs, unloading ----------
    fun newBackgroundTab(url: String, after: Tab?, priv: Boolean): Tab {
        val t = Tab(seq++, if (priv) null else after?.groupId)
        t.isPrivate = priv
        t.url = url
        t.title = url
        t.openerId = after?.id // Back in this tab returns to the tab the link was in
        t.linkOpened = after != null
        val at = if (after != null) tabs.indexOf(after) + 1 else tabs.size
        tabs.add(at.coerceIn(0, tabs.size), t)
        return t
    }

    /** The notice "Opened in a new tab" with a button that moves to that tab. */
    var openedNotice by mutableStateOf<OpenedNotice?>(null)

    fun openTab(id: Long) {
        if (tabs.any { it.id == id }) { currentId = id; switcherOpen = false }
        openedNotice = null
    }

    /** A long press on a link: ask the page what is under the finger (works even when the site blocks its own context menu). */
    fun requestLinkMenu(t: Tab) {
        val wv = t.webView ?: return
        val r = wv.hitTestResult
        val type = r.type
        if (type != WebView.HitTestResult.SRC_ANCHOR_TYPE && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) return
        val extra = r.extra
        val handler = android.os.Handler(android.os.Looper.getMainLooper()) { m ->
            val d = m.data
            val url = d.getString("url")?.takeIf { it.isNotBlank() } ?: extra
            if (!url.isNullOrBlank()) linkMenu = LinkInfo(url, d.getString("title")?.trim().orEmpty(), t.id)
            true
        }
        wv.requestFocusNodeHref(handler.obtainMessage())
    }

    /** Moves a whole group, as one block, next to the tabs in [ref]. */
    fun moveGroupNextTo(gid: Long, ref: List<Tab>, after: Boolean) {
        val block = tabs.filter { it.groupId == gid }
        if (block.isEmpty()) return
        val sorted = ref.filter { it.groupId != gid }.sortedBy { tabs.indexOf(it) }
        val anchor = (if (after) sorted.lastOrNull() else sorted.firstOrNull()) ?: return
        tabs.removeAll(block)
        val i = tabs.indexOf(anchor)
        tabs.addAll(if (after) i + 1 else i, block)
    }

    fun touch(t: Tab) { t.lastUsed = System.currentTimeMillis() }

    /** Keeps only the most recently used pages alive; the others are unloaded and reload when you open them again. */
    fun trimWebViews(keep: Int = maxLoadedTabs) {
        val live = tabs.filter { it.webView != null && it.id != currentId }
        val extra = live.size + 1 - keep
        if (extra <= 0) return
        val now = System.currentTimeMillis()
        live.filter { !(it.openerId != null && now - it.lastUsed < 120_000) }.sortedBy { it.lastUsed }.take(extra).forEach { unload(it) }
    }

    private fun unload(t: Tab) {
        val wv = t.webView ?: return
        saveWebState(t) // the tab keeps its history while it is unloaded
        stopMediaOf(t)
        t.cancelWork()
        (wv.parent as? android.view.ViewGroup)?.removeView(wv)
        wv.destroy()
        t.webView = null
        t.canGoBack = false; t.canGoForward = false
        t.painted = false; t.progress = 100
    }

    // ---------- the browser's own rotation button ----------

    var rotateTarget by mutableStateOf<Int?>(null) // the orientation the phone is held in, shown as a button for a few seconds
    private var rotateDismissed = false // the button has been shown and has gone: it needs the phone to come back first
    private var rotateCandidate: Int? = null
    private val rotateHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val rotateApply = Runnable {
        rotateTarget = rotateCandidate
        rotateHandler.removeCallbacks(rotateHide)
        rotateHandler.postDelayed(rotateHide, 5000) // visible for 5 seconds
    }
    private val rotateHide = Runnable { rotateTarget = null; rotateDismissed = true }

    private val rotateShowAbove = 60 // degrees away from the app's direction before the button shows
    private val rotateResetBelow = 30 // degrees away from it the phone must come back under before the button can show again

    private fun angleBetween(a: Int, b: Int): Int { val d = kotlin.math.abs(a - b) % 360; return if (d > 180) 360 - d else d }

    /**
     * Called by the sensor listener (only in the screen rotation mode "Rotation button", which ignores the system's rotation).
     * The button shows when the phone has been turned over 60 degrees away from the way the app is turned, and has stayed
     * there for half a second. It stays for 5 seconds. After that it needs the phone to come back to within 30 degrees of the
     * app's own direction before it can show again; between 30 and 60 degrees nothing is reset or shown.
     */
    fun onDeviceOrientation(degrees: Int, displayRotation: Int) {
        val portrait = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val landscape = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        val reverseLandscape = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        if (orientationMode != 4 || degrees == android.view.OrientationEventListener.ORIENTATION_UNKNOWN) {
            rotateHandler.removeCallbacks(rotateApply); rotateHandler.removeCallbacks(rotateHide)
            rotateCandidate = null; rotateTarget = null; rotateDismissed = false
            return
        }
        // the sensor angle that matches how the app is turned now
        val appAngle = when (displayRotation) {
            android.view.Surface.ROTATION_0 -> 0
            android.view.Surface.ROTATION_90 -> 270
            android.view.Surface.ROTATION_270 -> 90
            else -> 180
        }
        val away = angleBetween(degrees, appAngle)
        if (away < rotateResetBelow) { // back near the app's own direction: the button is not needed and the next turn may show it again
            rotateHandler.removeCallbacks(rotateApply); rotateHandler.removeCallbacks(rotateHide)
            rotateCandidate = null; rotateTarget = null; rotateDismissed = false
            return
        }
        if (away < rotateShowAbove || rotateDismissed || rotateTarget != null) { // in between, already shown, or waiting for the reset
            if (away < rotateShowAbove) { rotateHandler.removeCallbacks(rotateApply); rotateCandidate = null }
            return
        }
        val want: Int? = when {
            degrees <= 45 || degrees >= 315 -> portrait
            degrees in 46..134 -> reverseLandscape
            degrees in 226..314 -> landscape
            else -> null
        }
        if (want == null || want == rotateCandidate) return // nothing to offer, or the half-second timer is already running for it
        rotateCandidate = want
        rotateHandler.removeCallbacks(rotateApply)
        rotateHandler.postDelayed(rotateApply, 500) // the phone has to stay turned for a moment
    }

    /** The rotation button was tapped: turn the app the way the phone is held, and keep it there. */
    fun rotateNow() {
        val a = ctx as? android.app.Activity ?: return
        rotateTarget?.let { a.requestedOrientation = it }
        rotateHandler.removeCallbacks(rotateHide)
        rotateTarget = null
        rotateDismissed = false
    }

    fun applyOrientation() {
        val a = ctx as? android.app.Activity ?: return
        a.requestedOrientation = when (orientationMode) {
            1 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR // rotates even when auto-rotate is off
            2 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            3 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            4 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED // stays as it is until the button is used
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    fun exitCustomView() {
        customCb?.onCustomViewHidden()
        customView = null
        customCb = null
        fullscreen = prevFullscreen
    }

    // ---------- force dark at document start, browser identity ----------
    /** The WebView's own darkening: fast and steady, and it is switched per site below. Our script is only the fallback. */
    private val nativeDark: Boolean by lazy { WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING) }

    private val docStartOk: Boolean by lazy { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }

    private fun desktopCfgJs(): String =
        "window.__deskCfg=" + JSONObject().put("all", desktopSite).put("hosts", JSONArray(desktopSites.toList())).toString() + ";"

    /** The browser's scripts for every page and frame. Sites in compatibility mode get none of them, not even their names. */
    private fun darkScript(): String = plainGate(darkScriptBody() + "\n" + MEDIA_JS)

    private fun plainGate(js: String): String =
        "(function(){var h=(function(){try{var a=location.ancestorOrigins;if(a&&a.length)return new URL(a[a.length-1]).hostname;}catch(e){}return location.hostname;})().replace(/^www\\./,'');" +
            "if(" + JSONArray(compatSites.toList()).toString() + ".indexOf(h)>=0)return;\n" + js + "\n})();"

    private fun darkScriptBody(): String =
        "window.__dkCfg=" + JSONObject().put("on", forceDark && !nativeDark).put("ex", JSONArray((darkExceptions + compatSites + invertSites).toList())).toString() + ";\n" + DARK_JS +
            "\nwindow.__invCfg=" + JSONArray(invertSites.toList()).toString() + ";\n" + INVERT_JS +
            "\n" + desktopCfgJs() + "\n" + DESKTOP_JS

    fun installDark(wv: WebView, t: Tab) {
        if (!docStartOk) return
        runCatching { t.darkHandler?.remove() }
        t.darkHandler = runCatching { WebViewCompat.addDocumentStartJavaScript(wv, darkScript(), setOf("*")) }.getOrNull()
    }

    /** Call after the force-dark setting or an exception changed; takes effect on the next page load. */
    fun refreshDark() {
        tabs.forEach { t -> t.webView?.let { installDark(it, t) } }
    }

    /** The desktop identity: the same Chrome version as the phone's, so sites do not call it out of date. */
    private val desktopUa: String by lazy {
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/" + chromeVersion.first + ".0.0.0 Safari/537.36"
    }

    private val chromeVersion: Pair<String, String> by lazy {
        val m = Regex("Chrome/(\\d+)\\.(\\d+\\.\\d+\\.\\d+)").find(WebSettings.getDefaultUserAgent(ctx))
        val major = m?.groupValues?.get(1) ?: "131"
        major to (major + "." + (m?.groupValues?.get(2) ?: "0.0.0"))
    }

    /** The client hints say "Chrome", not "Android WebView": sites such as Notion and Cloudflare look at them. */
    private fun applyChromeBrands(wv: WebView, desktop: Boolean = desktopSite) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        val (major, full) = chromeVersion
        fun brand(name: String, maj: String, fullV: String) =
            UserAgentMetadata.BrandVersion.Builder().setBrand(name).setMajorVersion(maj).setFullVersion(fullV).build()
        val md = UserAgentMetadata.Builder()
            .setBrandVersionList(listOf(brand("Chromium", major, full), brand("Google Chrome", major, full), brand("Not_A Brand", "24", "24.0.0.0")))
            .setMobile(!desktop)
            .setPlatform(if (desktop) "Linux" else "Android")
            .build()
        WebSettingsCompat.setUserAgentMetadata(wv.settings, md)
    }

    // ---------- undo, compatibility mode, browser identity ----------
    fun undoClose() {
        val u = undoInfo ?: return
        undoInfo = null
        u.group?.let { g -> if (groups.none { it.id == g.id }) groups.add(TabGroup(g.id, g.name, g.color)) }
        var cur: Long? = null
        for (st in u.tabs.sortedBy { it.index }) {
            val t = Tab(st.id, st.groupId).apply { url = st.url; title = st.title; isPrivate = st.priv; createdAt = st.created }
            tabs.add(st.index.coerceIn(0, tabs.size), t)
            if (st.wasCurrent) cur = st.id
        }
        cur?.let { currentId = it }
        u.closed?.let { recent.remove(it) }
    }

    /** Compatibility mode: for this site nothing is injected or blocked, and the page gets a plain viewport. */
    fun toggleCompat(host: String) {
        if (host.isEmpty()) return
        if (!compatSites.remove(host)) compatSites.add(host)
        applyToAll()
        refreshDark()
    }

    /** Invert page: the colour filter of the view (invert + hue rotate 180, the same as the CSS filter the page uses on media). */
    private val invertPaint by lazy {
        android.graphics.Paint().apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(
                floatArrayOf(
                    0.574f, -1.430f, -0.144f, 0f, 255f,
                    -0.426f, -0.430f, -0.144f, 0f, 255f,
                    -0.426f, -1.430f, 0.856f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
    }

    /**
     * The area the page has not drawn yet (after a fast scroll) shows the view's background colour. Giving the view the colour
     * of the page itself makes that area blend in instead of flashing white or black. Pages under force dark keep black.
     */
    private fun matchBackground(v: WebView, t: Tab) {
        if (hostOf(v.url ?: t.url) in compatSites) return
        if (forceDarkFor(hostOf(v.url ?: t.url))) return
        v.evaluateJavascript(
            "(function(){function c(e){return e?getComputedStyle(e).backgroundColor:''}" +
                "var x=c(document.documentElement);if(!x||x==='rgba(0, 0, 0, 0)'||x==='transparent')x=c(document.body);return x||''})()"
        ) { raw ->
            val m = Regex("""rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)""").find(raw ?: "") ?: return@evaluateJavascript
            val alpha = m.groupValues[4].toFloatOrNull() ?: 1f
            if (alpha < 0.9f) return@evaluateJavascript
            val (r, g, b) = m.groupValues.drop(1).take(3).map { it.toInt().coerceIn(0, 255) }
            v.setBackgroundColor(android.graphics.Color.rgb(r, g, b))
        }
    }

    private fun applyInvert(v: WebView, host: String) {
        if (host in invertSites) v.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, invertPaint)
        else v.setLayerType(android.view.View.LAYER_TYPE_NONE, null)
    }

    private fun applySite(v: WebView, host: String) {
        (v as? BrowserWebView)?.setBridges(host !in compatSites) // compatibility mode: nothing of the browser's is visible to the page
        applyInvert(v, host)
        // desktop or phone identity of this site (global setting or this site's own toggle)
        val desktop = desktopFor(host)
        v.settings.userAgentString = if (desktop) desktopUa else cleanUA
        applyChromeBrands(v, desktop)
        if (nativeDark) runCatching { WebSettingsCompat.setAlgorithmicDarkeningAllowed(v.settings, forceDarkFor(host)) }
        val compat = host in compatSites
        v.settings.useWideViewPort = !compat || desktopFor(host)
        v.settings.loadWithOverviewMode = !compat || desktopFor(host)
    }

    // sites (Notion, Cloudflare checks) look for window.chrome, which a plain WebView does not have
    private val IDENTITY_JS = "(function(){if(!window.chrome){window.chrome={app:{isInstalled:false},runtime:{},csi:function(){return {};},loadTimes:function(){return {};}};}})();"

    private fun installIdentity(wv: WebView) {
        if (!docStartOk) return
        runCatching { WebViewCompat.addDocumentStartJavaScript(wv, IDENTITY_JS, setOf("*")) }
    }

    // ---------- favicons ----------
    private val faviconDir = File(ctx.filesDir, "favicons").apply { mkdirs() }
    private val faviconCache = android.util.LruCache<String, Bitmap>(120)
    private fun faviconFile(host: String) = File(faviconDir, host.replace(Regex("[^a-z0-9.-]"), "_") + ".png")

    fun cachedFavicon(host: String): Bitmap? = if (host.isEmpty()) null else faviconCache.get(host)

    fun loadFavicon(host: String): Bitmap? {
        if (host.isEmpty()) return null
        return faviconCache.get(host)
            ?: faviconFile(host).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }?.also { faviconCache.put(host, it) }
    }

    private fun saveFavicon(host: String, icon: Bitmap) {
        if (host.isEmpty()) return
        val small = if (icon.width > 64) Bitmap.createScaledBitmap(icon, 64, 64, true) else icon
        faviconCache.put(host, small)
        faviconVersion++
        ioScope.launch { runCatching { FileOutputStream(faviconFile(host)).use { small.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
    }

    // ---------- private profile ----------
    private val profilesOk: Boolean by lazy { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }
    private var warnedShared = false

    /** Private tabs live in their own browser profile: their own cookies, logins and site storage. */
    private fun usePrivateProfile(wv: WebView) {
        if (profilesOk) {
            runCatching {
                ProfileStore.getInstance().getOrCreateProfile(PRIVATE_PROFILE)
                WebViewCompat.setProfile(wv, PRIVATE_PROFILE)
            }
        } else if (!warnedShared) {
            warnedShared = true
            toast("This phone's WebView cannot separate private tabs: cookies are shared")
        }
    }

    /** Forgets everything the private profile stored (called when no private tab is left). */
    fun wipePrivateProfile() {
        if (!profilesOk) return
        runCatching {
            ProfileStore.getInstance().getProfile(PRIVATE_PROFILE)?.let { p ->
                p.cookieManager.removeAllCookies(null)
                p.webStorage.deleteAllData()
                p.geolocationPermissions.clearAll()
            }
        }
    }

    // ---------- backups & private tabs ----------
    private val backupDir = File(ctx.filesDir, "backups").apply { mkdirs() }

    fun autoBackups(): List<File> =
        backupDir.listFiles()?.filter { it.name.startsWith("auto-") }?.sortedByDescending { it.name } ?: emptyList()

    /** A daily safety copy (no private tabs, no DeepL key); the last 7 are kept. */
    private fun autoBackup() {
        val name = "auto-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".json"
        val json = backupJson()
        ioScope.launch {
            runCatching {
                File(backupDir, name).writeText(json)
                autoBackups().drop(7).forEach { it.delete() }
            }
        }
    }

    fun restoreBackup(text: String): Boolean {
        val valid = runCatching { JSONObject(text).has("tabs") }.getOrDefault(false)
        if (!valid) return false
        thumbDir.listFiles()?.forEach { it.delete() }
        // the saved histories and page copies belong to the old tabs and their numbers
        stateDir.listFiles()?.forEach { it.delete() }
        offline.keepOnly(emptySet())
        thumbCache.evictAll(); smallCache.evictAll()
        applyJson(text)
        if (tabs.isEmpty()) newTab()
        openGroup = null; selection.clear()
        save()
        return true
    }

    fun expirePrivate() {
        val now = System.currentTimeMillis()
        tabs.filter { it.isPrivate && now - it.createdAt > PRIVATE_LIFETIME_MS }.forEach { closeTab(it, record = false) }
        if (tabs.none { it.isPrivate }) wipePrivateProfile()
    }

    fun onStop() {
        if (!switcherOpen) current?.let { capture(it) {} }
        // every loaded tab: its history to a file, and a copy of its page if it has changed
        tabs.forEach { t -> if (t.webView != null) { saveWebState(t); if (t.snapshotStale) snapshot(t) } }
        save()
        autoBackup()
    }

    private fun stateJson(forBackup: Boolean): JSONObject {
        val o = JSONObject()
        o.put("seq", seq); o.put("current", currentId)
        o.put("oled", oled); o.put("forceDark", forceDark); o.put("accent", accent.toArgb())
        o.put("engineName", engineName); o.put("engineUrl", engineUrl)
        o.put("js", javascript); o.put("block3p", blockThirdParty); o.put("desktop", desktopSite); o.put("debuglog", debugLog); o.put("desktopSites", JSONArray(desktopSites.toList()))
        o.put("zoom", textZoom); o.put("readerFont", readerFont); o.put("readerDark", readerDark); o.put("sens", scrollSens); o.put("adblock", adBlock); o.put("ttarget", translateTarget); o.put("inertia", swipeInertia); o.put("tengine", translateEngine); if (!forBackup) o.put("dkey", Secrets.encrypt(deeplKey)); o.put("orient", orientationMode)
        o.put("groups", JSONArray().also { a ->
            groups.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color.toArgb())) }
        })
        o.put("tabs", JSONArray().also { a ->
            tabs.filter { !forBackup || !it.isPrivate }.forEach {
                a.put(JSONObject().put("id", it.id).put("url", it.url).put("title", it.title).put("group", it.groupId ?: -1L)
                    .put("priv", it.isPrivate).put("created", it.createdAt))
            }
        })
        o.put("recent", JSONArray().also { a ->
            recent.forEach { c ->
                a.put(JSONObject().put("id", c.id).put("gn", c.groupName ?: JSONObject.NULL)
                    .put("gc", c.groupColor ?: 0).put("from", c.fromGroupId ?: -1L)
                    .put("tabs", JSONArray().also { ta ->
                        c.tabs.forEach { ta.put(JSONObject().put("t", it.title).put("u", it.url)) }
                    }))
            }
        })
        o.put("history", JSONArray().also { a ->
            history.take(2000).forEach { a.put(JSONObject().put("t", it.title).put("u", it.url).put("ts", it.time)) }
        })
        o.put("adEx", JSONArray(adExceptions.toList()))
        o.put("popupEx", JSONArray(popupSites.toList()))
        o.put("compat", JSONArray(compatSites.toList()))
        o.put("darkEx", JSONArray(darkExceptions.toList()))
        o.put("invert", JSONArray(invertSites.toList()))
        o.put("bookmarks", JSONArray().also { a ->
            bookmarks.forEach { a.put(JSONObject().put("id", it.id).put("t", it.title).put("u", it.url)) }
        })
        return o
    }

    /** The saved state lives in a file, written in one piece (AtomicFile: a crash half way keeps the old file). */
    private val stateFile by lazy { AtomicFile(File(ctx.filesDir, "state.json")) }

    fun save() {
        val bytes = stateJson(forBackup = false).toString().toByteArray()
        val out = stateFile.startWrite()
        try {
            out.write(bytes)
            stateFile.finishWrite(out)
        } catch (e: Exception) {
            stateFile.failWrite(out)
        }
    }

    fun backupJson(): String = stateJson(forBackup = true).toString(2)

    fun restore(): Boolean {
        val ok = restoreSaved()
        if (ok) { // files of tabs that are gone
            val ids = tabs.map { it.id }.toSet()
            offline.keepOnly(ids)
            stateDir.listFiles()?.forEach { f -> val id = f.name.substringBefore('.').toLongOrNull(); if (id == null || id !in ids) f.delete() }
        }
        return ok
    }

    private fun restoreSaved(): Boolean {
        val fromFile = runCatching { String(stateFile.readFully()) }.getOrNull()
        if (fromFile != null) return applyJson(fromFile)
        // older versions kept the state in SharedPreferences: read it once, move it to the file
        val old = prefs.getString("state", null) ?: return false
        val ok = applyJson(old)
        if (ok) { save(); prefs.edit().remove("state").apply() }
        return ok
    }

    /** Replaces everything with the contents of a saved state or a backup. */
    fun applyJson(s: String): Boolean {
        tabs.forEach { it.cancelWork(); it.webView?.destroy(); it.webView = null }
        tabs.clear(); groups.clear(); recent.clear(); history.clear(); bookmarks.clear()
        runCatching {
            val o = JSONObject(s)
            seq = o.getLong("seq")
            oled = o.optBoolean("oled", true)
            forceDark = o.optBoolean("forceDark", true)
            accent = Color(o.optInt("accent", Color(0xFFE08A90).toArgb()))
            engineName = o.optString("engineName", engineName)
            engineUrl = o.optString("engineUrl", engineUrl)
            javascript = o.optBoolean("js", true)
            blockThirdParty = o.optBoolean("block3p", false)
            desktopSite = o.optBoolean("desktop", false)
            debugLog = o.optBoolean("debuglog", false)
            DebugLog.enabled = debugLog
            desktopSites.clear()
            o.optJSONArray("desktopSites")?.let { a -> for (i in 0 until a.length()) desktopSites.add(a.getString(i)) }
            textZoom = o.optInt("zoom", 100)
            readerFont = o.optInt("readerFont", 19)
            readerDark = o.optBoolean("readerDark", true)
            scrollSens = o.optInt("sens", 100).coerceIn(20, 500)
            adBlock = o.optBoolean("adblock", true)
            translateTarget = o.optString("ttarget", "")
            adExceptions.clear(); darkExceptions.clear()
            o.optJSONArray("adEx")?.let { a -> for (i in 0 until a.length()) adExceptions.add(a.getString(i)) }
            popupSites.clear()
            o.optJSONArray("popupEx")?.let { a -> for (i in 0 until a.length()) popupSites.add(a.getString(i)) }
            o.optJSONArray("darkEx")?.let { a -> for (i in 0 until a.length()) darkExceptions.add(a.getString(i)) }
            invertSites.clear()
            o.optJSONArray("invert")?.let { a -> for (i in 0 until a.length()) invertSites.add(a.getString(i)) }
            compatSites.clear()
            o.optJSONArray("compat")?.let { a -> for (i in 0 until a.length()) compatSites.add(a.getString(i)) }
            swipeInertia = o.optInt("inertia", 25).coerceIn(0, 200)
            orientationMode = o.optInt("orient", 0)
            translateEngine = o.optString("tengine", "mlkit")
            if (o.has("dkey")) deeplKey = Secrets.decrypt(o.optString("dkey", ""))
            val ga = o.getJSONArray("groups")
            for (i in 0 until ga.length()) {
                val j = ga.getJSONObject(i)
                groups.add(TabGroup(j.getLong("id"), j.getString("name"), Color(j.getInt("color"))))
            }
            val ta = o.getJSONArray("tabs")
            for (i in 0 until ta.length()) {
                val j = ta.getJSONObject(i)
                val g = j.getLong("group")
                val priv = j.optBoolean("priv", false)
                val created = j.optLong("created", System.currentTimeMillis())
                if (priv && System.currentTimeMillis() - created > PRIVATE_LIFETIME_MS) continue // private tabs expire after a day
                tabs.add(Tab(j.getLong("id"), g.takeIf { it >= 0 }).apply {
                    url = j.getString("url"); title = j.getString("title")
                    isPrivate = priv; createdAt = created
                })
            }
            currentId = o.getLong("current")
        }.onFailure { tabs.clear(); groups.clear() }
        runCatching {
            val ra = JSONObject(s).getJSONArray("recent")
            for (i in 0 until ra.length()) {
                val j = ra.getJSONObject(i)
                val tl = j.getJSONArray("tabs")
                val list = (0 until tl.length()).map { k -> tl.getJSONObject(k).let { ClosedTab(it.getString("t"), it.getString("u")) } }
                if (list.isEmpty()) continue
                recent.add(Closed(j.getLong("id"), list, if (j.isNull("gn")) null else j.getString("gn"),
                    j.getInt("gc"), j.getLong("from").takeIf { it >= 0 }))
            }
        }
        runCatching {
            val ha = JSONObject(s).getJSONArray("history")
            for (i in 0 until ha.length()) {
                val j = ha.getJSONObject(i)
                history.add(HistoryItem(j.getString("t"), j.getString("u"), j.getLong("ts")))
            }
        }
        runCatching {
            val ba = JSONObject(s).getJSONArray("bookmarks")
            for (i in 0 until ba.length()) {
                val j = ba.getJSONObject(i)
                bookmarks.add(Bookmark(j.getLong("id"), j.getString("t"), j.getString("u")))
            }
        }
        if (tabs.isEmpty()) return false
        if (current == null) currentId = tabs.first().id
        return true
    }

    // ---------- web ----------
    fun load(t: Tab, input: String, markHome: Boolean = true) {
        val s = input.trim()
        val u = when {
            s.startsWith("http://") || s.startsWith("https://") -> s
            !s.contains(" ") && s.contains(".") -> "https://$s"
            else -> engineUrl.replace("%s", Uri.encode(s))
        }
        val existing = t.webView
        // a tab that shows the new tab page gets the home page as the first entry of its history,
        // so Back from the first page returns to the bookmarks
        val fromEmpty = markHome && existing == null && (t.url.isEmpty() || t.home)
        t.url = u
        t.error = null
        t.progress = 0
        t.painted = false
        existing?.let { applySite(it, hostOf(u)) }
        if (existing != null) existing.loadUrl(u)
        else { if (fromEmpty) t.pendingUrl = u; webViewFor(t) }
    }

    fun toggleReader(t: Tab) {
        val wv = t.webView ?: return
        if (!t.reader) {
            t.reader = true
            t.translated = false
            wv.evaluateJavascript(READER_JS.replace("%FS%", readerFont.toString()).replace("%D%", readerDark.toString()), null)
            readerIsolation(t)
        } else {
            t.reader = false
            t.translated = false
            wv.evaluateJavascript(READER_OFF_JS, null)
            readerIsolation(t)
            if (forceDarkFor(hostOf(t.url))) wv.evaluateJavascript(darkScript(), null)
        }
    }

    /** The reader has its own light and dark themes: force dark and invert page must not touch it, and they come back when it closes. */
    private fun readerIsolation(t: Tab) {
        val wv = t.webView ?: return
        val host = hostOf(t.url)
        if (nativeDark) runCatching { WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, !t.reader && forceDarkFor(host)) }
        if (!t.reader && host in invertSites) wv.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, invertPaint)
        else wv.setLayerType(android.view.View.LAYER_TYPE_NONE, null)
        wv.evaluateJavascript("(function(){var s=document.getElementById('__inv_style');if(s)s.disabled=" + t.reader + ";})()", null)
    }

    fun translateReader(t: Tab, quiet: Boolean = false) {
        val wv = t.webView ?: return
        val code = translateTarget.ifBlank { ReaderTranslate.defaultTarget() }
        t.translating = true
        ReaderTranslate.translate(t.scope, wv, code, translateEngine, deeplKey, false, { if (!quiet) toast(it) }) { ok ->
            t.translating = false
            if (!quiet) t.translated = ok
        }
    }

    /** The reader toolbar button: translate into the language from settings, or switch back to the original. */
    fun toggleTranslate(t: Tab) {
        val wv = t.webView ?: return
        if (t.translated) {
            ReaderTranslate.restore(wv, page = false)
            t.translated = false
        } else {
            if (translateEngine == "deepl" && deeplKey.isBlank()) { toast("Add your DeepL API key in Settings"); return }
            translateReader(t)
        }
    }

    /** Translates the normal page (not the reader) on the device, starting with the text that is on screen. */
    fun togglePageTranslate(t: Tab) {
        val wv = t.webView ?: return
        if (t.pageTranslated) {
            ReaderTranslate.restore(wv, page = true)
            t.pageTranslated = false
            return
        }
        t.pageTranslating = true
        ReaderTranslate.translate(t.scope, wv, translateTarget.ifBlank { ReaderTranslate.defaultTarget() }, "mlkit", "", true, { toast(it) }) { ok ->
            t.pageTranslating = false
            t.pageTranslated = ok
        }
    }

    /** Called by the reader page when new text was added at the end; keeps it translated if translation is on. */
    private inner class ReaderBridge(private val t: Tab) {
        @android.webkit.JavascriptInterface
        fun scrolled(y: Int, oldY: Int) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { onScroll(t, y, oldY) }
        }

        @android.webkit.JavascriptInterface
        fun scrolledEx(y: Int, oldY: Int, range: Int, extent: Int) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { onReaderScroll(t, y, oldY, range, extent) }
        }

        @android.webkit.JavascriptInterface
        fun updated() {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (t.reader && t.translated && !t.translating) translateReader(t, quiet = true)
            }
        }
    }

    /** Home button: show the new tab page, but keep the page and its history underneath. */
    /** The Home button: the home page becomes the next page in the tab's history. */
    fun goHome(t: Tab) {
        if (t.url.isEmpty() || t.home) return
        val wv = t.webView
        t.url = HOME_URL
        wv?.loadUrl(HOME_URL)
    }

    /** Sorts the tabs of a group by website (then by address), keeping the group where it is. */
    fun sortGroup(id: Long) {
        val slots = tabs.indices.filter { tabs[it].groupId == id }
        val sorted = slots.map { tabs[it] }.sortedWith(compareBy({ hostOf(it.url) }, { it.url }))
        slots.zip(sorted).forEach { (i, t) -> tabs[i] = t }
    }

    /** Back from a window the page opened (e.g. after tapping an ad): close it and return to the page that opened it. */
    fun closeToOpener() {
        val t = current ?: return
        val opener = tabs.firstOrNull { it.id == t.openerId }
        // a tab the user opened from a link or a search can be brought back with Undo; a window the page opened itself just closes
        closeTab(t, record = t.linkOpened && !t.isPrivate)
        if (opener != null) currentId = opener.id
    }

    fun goBack(t: Tab) { t.webView?.goBack() }

    fun goForward(t: Tab) { t.webView?.goForward() }

    fun canBack(t: Tab): Boolean {
        if (t.popup) {
            // a popup starts with an empty page in its history: that is not somewhere to go back to
            val l = t.webView?.copyBackForwardList()
            if (l != null && l.currentIndex <= 1 && l.getItemAtIndex(0)?.url == "about:blank") return false
        }
        return t.canGoBack
    }

    fun canForward(t: Tab): Boolean = t.canGoForward

    /** Scroll listener of the page: remembers where the page is scrolled to. */
    fun onScroll(t: Tab, y: Int, oldY: Int) {
        t.scrollY = y
        if (t.id != currentId) return
        noteScrollSpeed(kotlin.math.abs(y - oldY))
        (t.webView as? BrowserWebView)?.let { w ->
            sbRange = w.scrollRangePx().toFloat(); sbExtent = w.scrollExtentPx().toFloat(); sbY = y.toFloat(); sbStamp++
        }
    }

    /** Fast scrolling (over about 3000 dp/s for several events in a row) turns the scroll bar into a handle. */
    private fun noteScrollSpeed(moved: Int) {
        val now = System.nanoTime()
        val dt = now - lastScrollNs
        lastScrollNs = now
        if (now - zoomNs < 900_000_000L) { fastEvents = 0; return }
        if (moved <= 0 || dt !in 1..150_000_000L) return
        val dpPerMs = moved * 1_000_000f / dt / density
        if (dpPerMs > 3.2f) { fastEvents++; if (fastEvents >= 3) sbFast = true } else if (dpPerMs < 1.5f) fastEvents = 0
    }

    /** The reader view scrolls inside the page, so its scroll bar numbers come from the reader itself. */
    fun onReaderScroll(t: Tab, y: Int, oldY: Int, range: Int, extent: Int) {
        t.scrollY = y
        if (t.id != currentId) return
        noteScrollSpeed(kotlin.math.abs(y - oldY))
        sbRange = range.toFloat(); sbExtent = extent.toFloat(); sbY = y.toFloat(); sbStamp++
    }

    /** Moves the page (or the reader view) to a scroll position; used by the draggable scroll bar. */
    fun scrollCurrentTo(y: Int) {
        val t = current ?: return
        val wv = t.webView ?: return
        if (t.reader) {
            wv.evaluateJavascript(
                "(function(){var h=document.getElementById('__rdr'),S=h&&h.shadowRoot&&h.shadowRoot.getElementById('__scroll');if(S)S.scrollTop=" + y + ";})()", null
            )
        } else wv.scrollTo(0, y)
    }

    fun adBlockFor(host: String) = adBlock && host !in adExceptions && host !in compatSites
    fun forceDarkFor(host: String) = forceDark && host !in darkExceptions && host !in compatSites && host !in invertSites
    fun toggleInvert(host: String) {
        if (host.isEmpty()) return
        if (!invertSites.remove(host)) invertSites.add(host)
        refreshDark()
        tabs.forEach { t -> if (!t.reader) t.webView?.let { applyInvert(it, hostOf(t.url)) } }
    }
    /**
     * Reload. A Cloudflare check that has gone wrong leaves the tab on an address with a check token in it, and reloading that
     * repeats the failed check; so the token is dropped and the plain address is loaded, as typing the address would.
     */
    fun reload(t: Tab) {
        val wv = t.webView ?: return
        val u = t.url
        if (t.error != null && !u.contains("__cf_chl") && u.startsWith("http")) {
            // a page that failed is not reloaded as the same history step (that repeats the failure, for example a cache miss
            // after the tab has been unused for a long time): it is loaded afresh, as typing the address does
            t.error = null
            wv.loadUrl(u)
        } else if (u.contains("__cf_chl")) {
            val uri = Uri.parse(u)
            val b = uri.buildUpon().clearQuery()
            uri.queryParameterNames.filter { !it.startsWith("__cf_chl") }.forEach { n -> uri.getQueryParameters(n).forEach { v -> b.appendQueryParameter(n, v) } }
            t.error = null
            wv.loadUrl(b.build().toString())
        } else wv.reload()
    }

    /** The desktop version for one site only (the square in the site menu); the switch next to it is for all sites. */
    fun toggleDesktopSite(host: String) {
        if (host.isEmpty()) return
        if (!desktopSites.remove(host)) desktopSites.add(host)
        refreshDark()
        tabs.forEach { t -> t.webView?.let { applySite(it, hostOf(t.url)) } }
    }

    fun toggleBlockPopups(host: String) { if (host.isNotEmpty() && !popupSites.remove(host)) popupSites.add(host) }
    fun toggleAdException(host: String) { if (host.isNotEmpty() && !adExceptions.remove(host)) adExceptions.add(host) }
    fun toggleDarkException(host: String) {
        if (host.isNotEmpty() && !darkExceptions.remove(host)) darkExceptions.add(host)
        refreshDark()
    }

    fun toggleReaderDark(t: Tab) {
        readerDark = !readerDark
        t.webView?.evaluateJavascript(READER_THEME_JS.replace("%D%", readerDark.toString()), null)
    }

    private val cleanUA: String by lazy {
        WebSettings.getDefaultUserAgent(ctx).replace("; wv", "").replace(" Version/4.0", "")
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun applySettings(wv: WebView) {
        wv.settings.javaScriptEnabled = javascript
        wv.settings.domStorageEnabled = true
        wv.settings.textZoom = textZoom
        // look like Chrome (no "; wv" marker): Google and others refuse some sign-in flows in embedded WebViews
        wv.settings.userAgentString = if (desktopSite) desktopUa else cleanUA
        // popups, e.g. the account chooser of "Sign in with Google", open as tabs
        wv.settings.setSupportMultipleWindows(true)
        wv.settings.javaScriptCanOpenWindowsAutomatically = true
        wv.settings.mediaPlaybackRequiresUserGesture = false // browser games and videos start without an extra tap
        runCatching { applyChromeBrands(wv) }
        // like other browsers: honour the page's viewport tag and fit the page to the screen width
        applySite(wv, hostOf(wv.url ?: ""))
        // pinch zoom scales the page like a picture; the layout algorithm stays NORMAL so text never re-flows
        wv.settings.setSupportZoom(true)
        wv.settings.builtInZoomControls = true
        wv.settings.displayZoomControls = false
        wv.settings.layoutAlgorithm = android.webkit.WebSettings.LayoutAlgorithm.NORMAL
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, !blockThirdParty)
    }

    /** The debug log with a header of what is needed to read it: versions, identity and the settings that change how pages load. */
    fun debugReport(): String {
        val wvPackage = runCatching { WebViewCompat.getCurrentWebViewPackage(ctx) }.getOrNull()
        val cur = current
        return buildString {
            appendLine("Browser debug log")
            appendLine("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MODEL}")
            appendLine("WebView ${wvPackage?.packageName} ${wvPackage?.versionName}")
            appendLine("Current page: ${cur?.url}")
            appendLine("User agent: ${cur?.webView?.settings?.userAgentString}")
            appendLine("Settings: adBlock=$adBlock forceDark=$forceDark javascript=$javascript desktopAll=$desktopSite blockThirdPartyCookies=$blockThirdParty")
            appendLine("Sites with their own settings: adOff=${adExceptions.toList()} darkOff=${darkExceptions.toList()} invert=${invertSites.toList()} compat=${compatSites.toList()} newTabsBlocked=${popupSites.toList()} desktop=${desktopSites.toList()}")
            appendLine("Online: ${isOnline()}")
            appendLine("----")
            append(DebugLog.text())
        }
    }

    fun copyDebugLog() {
        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("debug log", debugReport()))
        toast("Debug log copied (" + DebugLog.size() + " lines)")
    }

    /**
     * A Cloudflare check page that keeps coming back (three times within two minutes in one tab) means the site does not accept this
     * browser's check. Nothing in the app can fix that, so the tab is offered to Chrome, which usually passes it.
     */
    private fun noteCheckPage(t: Tab) {
        val now = android.os.SystemClock.elapsedRealtime()
        t.checkHits.add(now)
        t.checkHits.removeAll { now - it > 120_000 }
        if (t.checkHits.size >= 3 && now - t.checkSuggestedAt > 600_000) {
            t.checkSuggestedAt = now
            val url = t.url
            if (t.id == currentId && url.startsWith("http")) {
                openedNotice = OpenedNotice(
                    t.id, "This site keeps asking for a check", actionLabel = "OPEN IN CHROME",
                    action = { openInChrome(url) }, durationMs = 12000
                )
            }
        }
    }

    private fun cookieNames(url: String?): String = runCatching {
        android.webkit.CookieManager.getInstance().getCookie(url)?.split(";")?.joinToString(",") { it.substringBefore("=").trim() } ?: "none"
    }.getOrDefault("?")

    /** For sites that will not work in a WebView: hand the page to Chrome, or to another browser if Chrome is not installed. */
    fun openInChrome(url: String) {
        if (url.isEmpty()) return
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { ctx.startActivity(Intent(view).setPackage("com.android.chrome")) }.isSuccess
        if (!ok) runCatching { ctx.startActivity(view) }.onFailure { toast("No browser found") }
    }

    fun applyToAll() {
        tabs.forEach { t -> t.webView?.let { applySettings(it); applySite(it, hostOf(t.url)) } }
        refreshDark() // the scripts that know the desktop setting are installed again
    }

    fun clearSiteData() {
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
    }

    fun clearCache() {
        WebView(ctx).apply { clearCache(true); destroy() }
    }

    /** A window the page opened itself: it becomes a tab to the right of the page that opened it. */
    private fun newPopupTab(opener: Tab): Tab {
        val t = Tab(seq++, opener.groupId)
        t.openerId = opener.id
        t.popup = true
        t.isPrivate = opener.isPrivate
        tabs.add((tabs.indexOf(opener) + 1).coerceIn(0, tabs.size), t)
        webViewFor(t) // an empty WebView: the page loads the popup content into it
        t.url = "about:blank"
        currentId = t.id
        return t
    }

    /** Creates the WebView lazily; restored tabs only load once they are opened. */
    fun webViewFor(t: Tab): WebView = t.webView ?: BrowserWebView(ctx).apply {
        // the "Search" action of the selection menu: the selected text is searched in a new tab to the right
        isVerticalScrollBarEnabled = false // the browser draws its own scroll bar, which keeps its length when the address bar hides
        onSearchSelection = { text ->
            // the search opens next to the page (in its group, if it has one); Back in the new tab returns to this page
            val nt = newTab(text, groupId = if (t.isPrivate) null else t.groupId, after = t, priv = t.isPrivate)
            nt.openerId = t.id
            nt.linkOpened = true
        }
        // rendering: keep the page rendered ahead of the screen and give its renderer a high priority, so a fast scroll finds tiles ready
        if (WebViewFeature.isFeatureSupported(WebViewFeature.OFF_SCREEN_PRERASTER)) runCatching { WebSettingsCompat.setOffscreenPreRaster(settings, true) }
        runCatching { setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
        if (t.isPrivate) usePrivateProfile(this) // must happen before anything else touches the WebView
        applySettings(this)
        if (t.isPrivate) settings.cacheMode = WebSettings.LOAD_NO_CACHE
        setBackgroundColor(if (forceDark) Color.Black.toArgb() else 0xFFFFFFFF.toInt())
        setOnScrollChangeListener { _, _, y, _, oy -> onScroll(t, y, oy) }
        readerBridge = ReaderBridge(t)
        mediaBridge = MediaBridge { playing, title, artist, art, pos, dur, caps -> onMedia(t, playing, title, artist, art, pos, dur, caps) }
        setBridges(hostOf(t.url) !in compatSites)
        installDark(this, t)
        installIdentity(this)
        // a long press on a link must not start a drag of the link; text selection is left alone
        setOnLongClickListener { v ->
            val ty = (v as WebView).hitTestResult.type
            ty == WebView.HitTestResult.SRC_ANCHOR_TYPE || ty == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        }
        val snapTask = Runnable { if (t.snapshotStale) snapshot(t) }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                if (r.url.host == HOME_HOST) { // the home page: answered here, nothing goes to the network
                    return if (r.isForMainFrame) WebResourceResponse("text/html", "utf-8", java.io.ByteArrayInputStream(HOME_HTML.toByteArray()))
                    else WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                }
                if (!r.isForMainFrame && r.url.path?.contains("/cdn-cgi/challenge-platform/h/g/orchestrate/") == true) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post { noteCheckPage(t) }
                }
                if (DebugLog.enabled) {
                    val u = r.url.toString()
                    if (r.isForMainFrame) {
                        val keep = setOf("user-agent", "sec-ch-ua", "sec-ch-ua-mobile", "sec-ch-ua-platform", "referer", "accept-language")
                        DebugLog.log("request MAIN ${r.method} $u redirect=${r.isRedirect} gesture=${r.hasGesture()} " + r.requestHeaders.filterKeys { it.lowercase() in keep })
                    } else if (u.contains("cloudflare") || u.contains("/cdn-cgi/")) DebugLog.log("request CHECK ${r.method} $u")
                }
                if (t.offlineForced || !isOnline()) { // no connection: the page and its files come from the saved copy
                    val copy = offline.serve(t.id, r.url.toString())
                    if (copy != null) {
                        if (r.isForMainFrame) {
                            t.fromCopy = true
                            android.os.Handler(android.os.Looper.getMainLooper()).post { toast("No connection: showing the saved copy") }
                        }
                        return copy
                    }
                }
                if (!r.isForMainFrame && adBlockFor(hostOf(t.url)) && AdBlock.isBlocked(r.url)) {
                    AdBlock.blocked.incrementAndGet()
                    DebugLog.log("blocked by ad block: ${r.url}")
                    return AdBlock.stub(r.url)
                }
                return null
            }
            override fun onScaleChanged(v: WebView, oldScale: Float, newScale: Float) {
                zoomNs = System.nanoTime(); fastEvents = 0; sbFast = false
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                DebugLog.log("navigate ${r.url} redirect=${r.isRedirect} main=${r.isForMainFrame} gesture=${r.hasGesture()}")
                applySite(v, hostOf(r.url.toString())) // the next page's own settings (desktop mode) from its first request
                // ad networks that open themselves as the page (pop-unders, redirects) are cancelled
                if (adBlockFor(hostOf(t.url)) && AdBlock.isPopHost(r.url)) { AdBlock.blocked.incrementAndGet(); return true }
                return false
            }
            override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, resp: WebResourceResponse) {
                if (!DebugLog.enabled) return
                val u = r.url.toString()
                if (r.isForMainFrame || u.contains("cloudflare") || u.contains("/cdn-cgi/")) {
                    val h = resp.responseHeaders
                    val keep = h?.filterKeys { it.lowercase() in setOf("cf-mitigated", "cf-ray", "server", "location", "content-type") }
                    DebugLog.log("http ${resp.statusCode} ${if (r.isForMainFrame) "MAIN " else ""}$u $keep")
                }
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: android.webkit.WebResourceError) {
                DebugLog.log("error ${e.errorCode} ${e.description} main=${r.isForMainFrame} ${r.url}")
                if (!r.isForMainFrame) return
                val network = e.errorCode == WebViewClient.ERROR_HOST_LOOKUP || e.errorCode == WebViewClient.ERROR_CONNECT || e.errorCode == WebViewClient.ERROR_TIMEOUT
                // a page restored from an old history step can have lost its cached copy: load the address afresh, once
                if (e.description?.toString()?.contains("ERR_CACHE_MISS") == true && !t.cacheRetried) {
                    t.cacheRetried = true
                    val again = r.url.toString()
                    v.post { v.loadUrl(again) }
                    return
                }
                if (network && !t.offlineForced && offline.has(t.id)) {
                    // the connection is down although the phone says it is up: open the saved copy instead of the error page
                    t.offlineForced = true
                    v.post { v.reload() }
                    return
                }
                t.error = e.description?.toString() ?: "Could not load the page"
            }
            override fun onPageStarted(v: WebView, url: String?, f: Bitmap?) {
                DebugLog.log("page start $url")
                t.reader = false; t.translated = false; t.pageTranslated = false; t.painted = false; t.error = null
                // unpainted areas show white unless force dark applies to this site (they used to be black everywhere)
                hostOf(url ?: t.url).let { h ->
                    // black behind dark pages; behind inverted pages white, which the view's colour filter turns black
                    applyInvert(v, h)
                    v.setBackgroundColor(if (forceDarkFor(h)) Color.Black.toArgb() else 0xFFFFFFFF.toInt())
                }
                applySite(v, hostOf(url ?: t.url))
                // a saved copy is shown without scripts (they would fail to fetch their data and could blank the page)
                v.settings.javaScriptEnabled = javascript && !(t.offlineForced || !isOnline())
                sync(v, url)
            }
            override fun onPageCommitVisible(v: WebView, url: String?) { t.painted = true; dark(v) }
            override fun onPageFinished(v: WebView, url: String?) {
                if (DebugLog.enabled) DebugLog.log("page finish $url title=${v.title} cookies=${cookieNames(url)}")
                if (url != null && url.startsWith(HOME_URL)) { // the home page entry: nothing to prepare
                    sync(v, url)
                    t.pendingUrl?.let { next -> t.pendingUrl = null; v.loadUrl(next) }
                    return
                }
                val fromCopy = t.fromCopy
                t.fromCopy = false; t.offlineForced = false; t.cacheRetried = false
                if (!fromCopy) { t.snapshotStale = true; v.removeCallbacks(snapTask); v.postDelayed(snapTask, 3500) } // a copy for offline use, once the page has settled
                sync(v, url); dark(v); if (!t.isPrivate) recordVisit(v.title, url)
                // desktop sites: once more after loading, in case the page added its own viewport tag late or the start script did not run
                if (desktopFor(hostOf(v.url ?: t.url))) v.evaluateJavascript(desktopCfgJs() + "\n" + DESKTOP_JS, null)
                matchBackground(v, t)
                v.postDelayed({ matchBackground(v, t) }, 800) // some sites set their colour a moment after loading
            }
            private fun dark(v: WebView) {
                val site = hostOf(v.url ?: t.url)
                if (!docStartOk && forceDarkFor(site)) v.evaluateJavascript(darkScript(), null)
                if (adBlockFor(site)) v.evaluateJavascript(AdBlock.COSMETIC_JS, null)
                if (site !in compatSites) v.evaluateJavascript(ZOOM_JS, null)
            }
            private fun sync(v: WebView, url: String?) {
                // while a new tab opens its first page, the home page entry that comes first is not shown as the tab's address
                if (url != null && !(t.pendingUrl != null && url.startsWith(HOME_URL))) t.url = url
                t.canGoBack = v.canGoBack()
                t.canGoForward = v.canGoForward()
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                if (DebugLog.enabled && (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR || m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.WARNING))
                    DebugLog.log("console ${m.messageLevel()} ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                return false
            }
            override fun onProgressChanged(v: WebView, p: Int) { t.progress = p }
            override fun onReceivedTitle(v: WebView, title: String?) { t.title = title ?: "" }

            override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                if (icon == null) return
                t.favicon = icon
                if (!t.isPrivate) saveFavicon(hostOf(view?.url ?: t.url), icon)
            }

            override fun onShowCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
                if (view == null) return
                customView = view
                customCb = callback
                prevFullscreen = fullscreen
                fullscreen = true
            }

            override fun onHideCustomView() {
                customView = null
                customCb = null
                fullscreen = prevFullscreen
            }

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                // no pop-ups the user did not ask for; and none at all on sites where new tabs are blocked
                DebugLog.log("new window asked by ${t.url} gesture=$isUserGesture blockedSite=${hostOf(t.url) in popupSites}")
                if (!isUserGesture || resultMsg == null || hostOf(t.url) in popupSites) {
                    if (isUserGesture && resultMsg != null) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastPopupToast > 2500) { lastPopupToast = now; toast("New tab blocked") }
                    }
                    return false
                }
                val popup = newPopupTab(t)
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = popup.webView
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                val pt = tabs.firstOrNull { it.webView === window } ?: return
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    val opener = pt.openerId?.let { id -> tabs.firstOrNull { it.id == id } }
                    closeTab(pt, record = false)
                    if (opener != null) currentId = opener.id
                }
            }
        }
        if (t.url.isNotEmpty()) {
            t.progress = 0; t.painted = false; applySite(this, hostOf(t.url))
            if (t.pendingUrl != null) {
                loadUrl(HOME_URL) // the home page first; onPageFinished opens the real page after it
                postDelayed({ t.pendingUrl?.let { next -> t.pendingUrl = null; loadUrl(next) } }, 2000) // in case that never reports back
            } else {
                // the tab's history comes back; its current page loads again (from the saved copy when there is no network)
                val saved = if (t.isPrivate) null else readWebState(t)
                if (saved == null || restoreState(saved) == null) loadUrl(t.url)
            }
        }
    }.also { t.webView = it; t.lastUsed = System.currentTimeMillis(); trimWebViews() }
}
