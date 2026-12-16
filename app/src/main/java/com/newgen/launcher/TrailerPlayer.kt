package com.newgen.launcher

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * Plays a YouTube trailer full-screen in a WebView using the official IFrame API.
 * The page is loaded with a real https base URL so the embed gets an origin/referrer
 * (otherwise YouTube refuses with error 152/153).
 */
class TrailerPlayer(
    private val context: Context,
    private val container: FrameLayout,
    private val listener: Listener,
) {
    interface Listener {
        fun onTrailerPlaying(startupMs: Long)
        fun onBufferingChanged(buffering: Boolean, elapsedMs: Long)
        fun onTrailerStalled()
        fun onTrailerEnded()
        fun onTrailerError(code: Int)
        fun onPreparationError(id: String, code: Int)
    }

    private val main = Handler(Looper.getMainLooper())
    private var active: Slot? = null
    private var prepared: Slot? = null
    val videoId get() = active?.id
    val isActive get() = active != null
    val playing get() = active?.let { it.started && it.bufferingSince == null } == true

    var muted = false
        private set
    var auto = false
        private set

    fun unmute() {
        muted = false
        auto = false
        val slot = active ?: return
        slot.bufferingSince?.let {
            main.removeCallbacks(slot.timeout)
            main.postAtTime(slot.timeout, it + MANUAL_STALL_MS)
        }
        if (slot.requested) slot.view.evaluateJavascript("player.unMute();player.setVolume(100)", null)
    }

    /** Only cue a fresh frame. No second stream, retained playback or shared player controls. */
    fun prepare(id: String) {
        if (id == videoId || prepared?.id == id) return
        discardPrepared()
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        if (memory.lowMemory || memory.availMem < memory.threshold + 96L * 1024 * 1024) return
        prepared = Slot(id)
    }

    fun discardPrepared() {
        val old = prepared ?: return
        prepared = null
        old.dispose()
    }

    fun play(id: String, muted: Boolean = false, auto: Boolean = muted) {
        val now = SystemClock.elapsedRealtime()
        stop(keepPrepared = true)
        this.muted = muted
        this.auto = auto
        // A WebView may have been suspended while hidden. Don't adopt a stale, unready frame.
        val next = prepared?.takeIf { it.id == id && (it.ready || now - it.createdAt < 6_000L) }
        if (next == null) discardPrepared()
        prepared = null
        val slot = next ?: Slot(id)
        active = slot
        slot.requestedAt = now
        slot.view.visibility = View.VISIBLE
        container.visibility = View.VISIBLE
        slot.startIfReady()
    }

    fun stop(keepPrepared: Boolean = false) {
        if (!keepPrepared) discardPrepared()
        val old = active
        active = null
        old?.dispose()
        container.animate().cancel()
        container.visibility = View.GONE
        container.alpha = 0f
    }

    // Identity checks also reject callbacks queued before a rapid browse, stop or renderer loss.
    @SuppressLint("SetJavaScriptEnabled")
    private inner class Slot(val id: String) {
        val createdAt = SystemClock.elapsedRealtime()
        var requestedAt = createdAt
        var ready = false
        var requested = false
        var started = false
        var bufferingSince: Long? = null
        val timeout = Runnable {
            if (active === this && bufferingSince != null) listener.onTrailerStalled()
        }
        val view = WebView(context).apply {
            visibility = View.INVISIBLE
            setBackgroundColor(Color.BLACK)
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.setSupportZoom(false)
            webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (prepared === this@Slot) discardPrepared()
                    else if (active === this@Slot) {
                        Log.w("NewGen", "Active trailer renderer lost, crashed=${detail.didCrash()}")
                        listener.onTrailerStalled()
                    }
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun getDefaultVideoPoster() =
                    android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
            }
            addJavascriptInterface(Bridge(this@Slot), "NewGen")
        }

        init {
            container.addView(view, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            ))
            view.loadDataWithBaseURL(ORIGIN + "/", html(id), "text/html", "utf-8", null)
        }

        fun startIfReady() {
            if (active !== this || !ready || requested) return
            requested = true
            view.evaluateJavascript("startPreview($muted)", null)
        }

        fun dispose() {
            main.removeCallbacks(timeout)
            container.removeView(view)
            view.destroy()
        }
    }

    private inner class Bridge(private val slot: Slot) {
        @JavascriptInterface
        fun onReady() {
            main.post {
                if (active !== slot && prepared !== slot) return@post
                slot.ready = true
                Log.i("NewGen", "Trailer iframe ready in ${SystemClock.elapsedRealtime() - slot.createdAt} ms")
                slot.startIfReady()
            }
        }

        @JavascriptInterface
        fun onState(state: Int) {
            main.post {
                if (active !== slot || !slot.requested) return@post
                val now = SystemClock.uptimeMillis()
                when (state) {
                    1 -> {
                        val since = slot.bufferingSince
                        slot.bufferingSince = null
                        main.removeCallbacks(slot.timeout)
                        if (!slot.started) {
                            slot.started = true
                            val delay = SystemClock.elapsedRealtime() - slot.requestedAt
                            Log.i("NewGen", "Trailer started in $delay ms")
                            listener.onTrailerPlaying(delay)
                        } else if (since != null) listener.onBufferingChanged(false, now - since)
                    }
                    // A PAUSED in the middle of a stall must not reset its original deadline.
                    2, 3 -> if (slot.started && slot.bufferingSince == null) {
                        slot.bufferingSince = now
                        main.postDelayed(slot.timeout, if (auto) PREVIEW_STALL_MS else MANUAL_STALL_MS)
                        listener.onBufferingChanged(true, 0)
                    }
                    0 -> listener.onTrailerEnded()
                }
            }
        }

        @JavascriptInterface
        fun onError(code: Int) {
            main.post {
                if (prepared === slot) {
                    discardPrepared()
                    listener.onPreparationError(slot.id, code)
                } else if (active === slot) {
                    Log.w("NewGen", "Trailer error $code")
                    listener.onTrailerError(code)
                }
            }
        }
    }

    private fun html(id: String) = """
<!DOCTYPE html>
<html><head>
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
<style>
html,body{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden}
#player{position:absolute;top:0;left:0;width:100%;height:100%;border:0}
</style></head>
<body>
<div id="player"></div>
<script>
var tag=document.createElement('script');tag.src='https://www.youtube.com/iframe_api';
document.body.appendChild(tag);
var player, begun=false, revealed=false, revealTimer;
// cc_load_policy alone does not stop auto-captions; unload the module whenever the API changes.
function noCaptions(){try{player.unloadModule('captions');player.unloadModule('cc');player.setOption('captions','track',{});}catch(x){}}
function startPreview(muted){
  if(begun)return;
  begun=true;
  try{
    if(muted){player.mute();}else{player.unMute();player.setVolume(100);}
    noCaptions();
    player.playVideo();
  }catch(x){NewGen.onError(-1);}
}
function onYouTubeIframeAPIReady(){
  player=new YT.Player('player',{
    width:'100%',height:'100%',videoId:'$id',
    // Initial video only. Native code promotes a ready player before requesting playback.
    playerVars:{autoplay:0,controls:0,disablekb:1,fs:0,rel:0,iv_load_policy:3,
      playsinline:1,cc_load_policy:0,enablejsapi:1,origin:'$ORIGIN'},
    events:{
      onReady:function(){NewGen.onReady();},
      onAutoplayBlocked:function(){NewGen.onError(-2);},
      onApiChange:function(e){noCaptions();},
      onStateChange:function(e){
        clearTimeout(revealTimer);
        if(e.data!==1){NewGen.onState(e.data);return;}
        noCaptions();
        // An initial PLAYING can immediately switch back to BUFFERING on a cold WebView.
        if(revealed){NewGen.onState(1);return;}
        revealTimer=setTimeout(function(){
          revealed=true;
          NewGen.onState(1);
        },150);
      },
      onError:function(e){clearTimeout(revealTimer);NewGen.onError(e.data);}
    }});
}
</script>
</body></html>
""".trimIndent()

    companion object {
        private const val PREVIEW_STALL_MS = 5_000L
        private const val MANUAL_STALL_MS = 15_000L
        const val ORIGIN = "https://com.newgen.launcher"
    }
}
