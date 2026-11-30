package com.example.carouselbrowser

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.JavascriptInterface
import java.net.HttpURLConnection
import java.net.URL

/*
 * MediaPlayback: media from web pages in the phone's own media controls.
 *
 * A script in every page (MEDIA_JS) reports when a <video> or <audio> starts, pauses or ends, and the title the page gives it
 * (navigator.mediaSession). MediaPlayback shows that in a media session: the notification with play/pause (and previous/next
 * when the page offers them), the lock screen, and the buttons of earbuds and car radios. Commands go back to the page the
 * same way. A foreground service keeps the app alive while something plays. Private tabs are never shown.
 */

/** Lets the service and the notification buttons reach the running MediaPlayback. */
object MediaHub {
    @Volatile var playback: MediaPlayback? = null
    @Volatile var service: Service? = null
}

class MediaPlayback(private val ctx: Context, private val control: (tabId: Long, command: String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val nm = ctx.getSystemService(NotificationManager::class.java)
    private var session: MediaSession? = null
    private var playing = false
    private var title = ""
    private var artist = ""
    private var posMs = 0L
    private var durMs = 0L
    private var caps = 0 // 1 = the page has a next track, 2 = a previous track
    private var art: Bitmap? = null
    private var artUrl = ""
    private var serviceRunning = false
    private var asked = false

    /** The tab whose media is shown, or -1. */
    var tabId = -1L
        private set

    /** Asked once, the first time something plays, so the notification can be shown (Android 13 and later). */
    var askNotificationPermission: (() -> Unit)? = null

    init {
        MediaHub.playback = this
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Media playback", NotificationManager.IMPORTANCE_LOW))
    }

    fun update(id: Long, isPlaying: Boolean, newTitle: String, newArtist: String, newArtUrl: String, posSec: Double, durSec: Double, newCaps: Int, icon: Bitmap?) {
        if (!isPlaying && id != tabId) return // another tab pausing does not change what is shown
        tabId = id
        playing = isPlaying
        title = newTitle
        artist = newArtist
        posMs = (posSec * 1000).toLong()
        durMs = (durSec * 1000).toLong()
        caps = newCaps
        if (newArtUrl.isNotEmpty() && newArtUrl != artUrl) { artUrl = newArtUrl; art = icon; fetchArt(newArtUrl) }
        else if (art == null) art = icon
        ensureSession()
        push()
        if (isPlaying) {
            if (!serviceRunning) {
                serviceRunning = true
                runCatching { ctx.startForegroundService(Intent(ctx, MediaService::class.java)) }
            }
            if (!asked && Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) { asked = true; askNotificationPermission?.invoke() }
        } else if (serviceRunning) {
            serviceRunning = false // paused: the notification stays, but the app no longer needs to be kept alive
            MediaHub.service?.stopForeground(Service.STOP_FOREGROUND_DETACH)
        }
    }

    /** Ends the session and removes the notification. */
    fun stop() {
        playing = false
        tabId = -1L
        serviceRunning = false
        session?.release()
        session = null
        nm.cancel(NOTIF_ID)
        MediaHub.service?.stopSelf()
    }

    /** A button of the notification or of earbuds. */
    fun command(name: String) {
        val id = tabId
        if (id < 0) return
        when (name) {
            "toggle" -> control(id, if (playing) "pause" else "play")
            "play", "pause", "next", "previous" -> control(id, name)
            "stop" -> { control(id, "stop"); stop() }
        }
    }

    private fun ensureSession() {
        if (session != null) return
        session = MediaSession(ctx, "Browser").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = command("play")
                override fun onPause() = command("pause")
                override fun onStop() = command("stop")
                override fun onSkipToNext() = command("next")
                override fun onSkipToPrevious() = command("previous")
                override fun onSeekTo(pos: Long) { control(tabId, "seek:" + (pos / 1000.0)) }
            })
        }
    }

    private fun push() {
        val s = session ?: return
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durMs)
        art?.let { meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        s.setMetadata(meta.build())
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO
        if ((caps and 1) != 0) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if ((caps and 2) != 0) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        s.setPlaybackState(
            PlaybackState.Builder().setActions(actions)
                .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, posMs, if (playing) 1f else 0f)
                .build()
        )
        s.isActive = true
        nm.notify(NOTIF_ID, buildNotification())
    }

    fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title.ifEmpty { "Playing" })
            .setContentText(artist)
            .setLargeIcon(art)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .setContentIntent(open)
            .setDeleteIntent(broadcast("stop"))
        val compact = ArrayList<Int>()
        var n = 0
        if ((caps and 2) != 0) { b.addAction(action(android.R.drawable.ic_media_previous, "Previous", "previous")); n++ }
        b.addAction(action(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play, if (playing) "Pause" else "Play", "toggle"))
        compact.add(n); n++
        if ((caps and 1) != 0) { b.addAction(action(android.R.drawable.ic_media_next, "Next", "next")); compact.add(n) }
        session?.let { b.setStyle(Notification.MediaStyle().setMediaSession(it.sessionToken).setShowActionsInCompactView(*compact.toIntArray())) }
        return b.build()
    }

    private fun broadcast(name: String) = PendingIntent.getBroadcast(
        ctx, name.hashCode(), Intent(ctx, MediaActionReceiver::class.java).setAction(name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun action(icon: Int, label: String, name: String) =
        Notification.Action.Builder(Icon.createWithResource(ctx, icon), label, broadcast(name)).build()

    /** The picture the page gives for the track (if any), fetched in the background. */
    private fun fetchArt(url: String) {
        Thread {
            val bmp = runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 4000
                    c.readTimeout = 4000
                    val bytes = c.inputStream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (out.size() < 2_000_000) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                        out.toByteArray()
                    }
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                    var sample = 1
                    while (o.outWidth / sample > 600) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                } finally { c.disconnect() }
            }.getOrNull()
            if (bmp != null) main.post { if (artUrl == url) { art = bmp; push() } }
        }.start()
    }

    private companion object {
        const val CHANNEL = "media"
        const val NOTIF_ID = 4711
    }
}

/** The foreground service that keeps the app alive while a page plays media. */
class MediaService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        MediaHub.service = this
        val n = MediaHub.playback?.buildNotification()
        if (n == null) { stopSelf(); return START_NOT_STICKY }
        if (Build.VERSION.SDK_INT >= 29) startForeground(4711, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(4711, n)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (MediaHub.service === this) MediaHub.service = null
        super.onDestroy()
    }
}

/** The buttons of the media notification. */
class MediaActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        MediaHub.playback?.command(intent.action ?: return)
    }
}

/** The page's report of its media (called from the script below, on a background thread). */
class MediaBridge(private val onState: (playing: Boolean, title: String, artist: String, art: String, pos: Double, dur: Double, caps: Int) -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun state(playing: Int, title: String?, artist: String?, art: String?, pos: Double, dur: Double, caps: Int) {
        main.post { onState(playing == 1, title.orEmpty(), artist.orEmpty(), art.orEmpty(), pos, dur, caps) }
    }
}

/**
 * Runs in every page and frame. Reports media events to MediaBridge and answers the commands of MediaPlayback
 * (window.__mediaControl). Commands reach media in frames through postMessage.
 */
val MEDIA_JS = """
(function(){
 if(window.__mediaInit)return; window.__mediaInit=1;
 var bridge=window.__mbridge;
 var cur=null, handlers={}, lastSent=0;
 function meta(){
  var m=null; try{m=navigator.mediaSession&&navigator.mediaSession.metadata}catch(e){}
  var art=''; try{ if(m&&m.artwork&&m.artwork.length){ art=m.artwork[m.artwork.length-1].src } }catch(e){}
  return {title:(m&&m.title)||document.title||'', artist:(m&&m.artist)||location.hostname, art:art};
 }
 function send(playing){
  if(!bridge)return;
  var md=meta();
  try{ bridge.state(playing?1:0, md.title, md.artist, md.art, cur?(cur.currentTime||0):0, (cur&&isFinite(cur.duration))?cur.duration:0, (handlers.nexttrack?1:0)|(handlers.previoustrack?2:0)); }catch(e){}
 }
 function onEvt(e){
  var t=e.target; if(!(t&&(t.tagName==='VIDEO'||t.tagName==='AUDIO')))return;
  if(e.type==='play'||e.type==='playing'){ cur=t; send(true); }
  else if(t===cur&&(e.type==='pause'||e.type==='ended')){ send(false); }
  else if(t===cur&&e.type==='timeupdate'){ var n=Date.now(); if(n-lastSent>4000){ lastSent=n; send(!t.paused); } }
 }
 ['play','playing','pause','ended','timeupdate'].forEach(function(n){ document.addEventListener(n,onEvt,true); });
 try{ var ms=navigator.mediaSession; if(ms&&ms.setActionHandler){ var orig=ms.setActionHandler.bind(ms); ms.setActionHandler=function(a,h){ handlers[a]=h; return orig(a,h); }; } }catch(e){}
 window.__mediaControl=function(cmd){
  try{
   if(cmd==='play'){ if(handlers.play) handlers.play(); else if(cur) cur.play(); }
   else if(cmd==='pause'){ if(handlers.pause) handlers.pause(); else if(cur) cur.pause(); }
   else if(cmd==='stop'){ if(cur) cur.pause(); }
   else if(cmd==='next'){ if(handlers.nexttrack) handlers.nexttrack(); }
   else if(cmd==='previous'){ if(handlers.previoustrack) handlers.previoustrack(); }
   else if(cmd.indexOf('seek:')===0&&cur){ cur.currentTime=parseFloat(cmd.slice(5)); }
  }catch(e){}
  try{ var fr=document.getElementsByTagName('iframe'); for(var i=0;i<fr.length;i++){ fr[i].contentWindow.postMessage({__mediaCmd:cmd},'*'); } }catch(e){}
 };
 window.addEventListener('message',function(e){ if(e.data&&e.data.__mediaCmd&&e.source===window.parent){ window.__mediaControl(e.data.__mediaCmd); } });
})();
"""
