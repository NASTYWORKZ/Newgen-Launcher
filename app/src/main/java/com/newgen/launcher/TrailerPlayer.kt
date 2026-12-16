package com.newgen.launcher

import android.annotation.SuppressLint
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
        fun onTrailerPlaying()
        fun onTrailerStalled()
        fun onTrailerEnded()
        fun onTrailerError(code: Int)
    }

    private val main = Handler(Looper.getMainLooper())
    private var bufferingSince: Long? = null
    private val stallTimeout = Runnable {
        val since = bufferingSince
        if (since != null && isActive) {
            Log.w("NewGen", "Trailer stalled for ${SystemClock.elapsedRealtime() - since} ms")
            listener.onTrailerStalled()
        }
    }
    private var webView: WebView? = null
    private var token = 0
    var videoId: String? = null
        private set

    val isActive get() = videoId != null

    /** True while playing muted (autoplay); [unmute] turns it into a normal trailer. */
    var muted = false
        private set

    /** True while this is an autoplayed trailer (muted or not); [unmute] makes it a normal one. */
    var auto = false
        private set

    fun unmute() {
        muted = false
        auto = false
        if (bufferingSince != null) {
            main.removeCallbacks(stallTimeout)
            main.postDelayed(stallTimeout, MANUAL_STALL_MS)
        }
        applyUnmute()
    }

    private fun applyUnmute() {
        webView?.evaluateJavascript("try{player.unMute();player.setVolume(100);}catch(x){}", null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun play(id: String, muted: Boolean = false, auto: Boolean = muted) {
        stop()
        val requestedAt = SystemClock.elapsedRealtime()
        videoId = id
        this.muted = muted
        this.auto = auto
        val myToken = ++token
        val wv = WebView(context).apply {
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
                    if (myToken != token || view !== webView) return true
                    Log.w("NewGen", "Active trailer renderer lost, crashed=${detail.didCrash()}")
                    webView = null
                    container.removeView(view)
                    view.destroy()
                    listener.onTrailerStalled()
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                // Hide the grey default video poster.
                override fun getDefaultVideoPoster() =
                    android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
            }
            addJavascriptInterface(Bridge(myToken, requestedAt), "NewGen")
        }
        container.removeAllViews()
        container.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        container.alpha = 0f
        container.visibility = View.VISIBLE
        webView = wv
        Log.i("NewGen", "Trailer WebView created in ${SystemClock.elapsedRealtime() - requestedAt} ms")
        wv.loadDataWithBaseURL(ORIGIN + "/", html(id, muted), "text/html", "utf-8", null)
    }

    fun stop() {
        token++
        main.removeCallbacks(stallTimeout)
        bufferingSince = null
        container.animate().cancel()
        videoId = null
        webView?.let { wv ->
            container.removeView(wv)
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.onPause()
            wv.removeAllViews()
            wv.destroy()
        }
        webView = null
        container.visibility = View.GONE
        container.alpha = 0f
    }

    private inner class Bridge(private val myToken: Int, private val requestedAt: Long) {
        private var started = false

        @JavascriptInterface
        fun onReady() {
            main.post {
                if (myToken != token) return@post
                Log.i("NewGen", "Trailer iframe ready in ${SystemClock.elapsedRealtime() - requestedAt} ms")
                // An unmute during loading can precede the iframe's initial mute.
                if (!muted) applyUnmute()
            }
        }

        @JavascriptInterface
        fun onState(state: Int) {
            main.post {
                if (myToken != token) return@post
                val now = SystemClock.elapsedRealtime()
                // A brief PAUSED between two BUFFERING events is not a recovery.
                if (state == 1 || state == 0) {
                    bufferingSince?.let { Log.i("NewGen", "Trailer buffering ended after ${now - it} ms, state=$state") }
                    bufferingSince = null
                    main.removeCallbacks(stallTimeout)
                }
                when (state) {
                    1 -> if (!started) {
                        started = true
                        Log.i("NewGen", "Trailer started in ${now - requestedAt} ms")
                        listener.onTrailerPlaying()
                    }
                    // Startup has a separate deadline. Repeated BUFFERING events must not reset this one.
                    3 -> if (started && bufferingSince == null) {
                        bufferingSince = now
                        main.postDelayed(stallTimeout, if (auto) PREVIEW_STALL_MS else MANUAL_STALL_MS)
                    }
                    0 -> listener.onTrailerEnded()
                }
            }
        }

        @JavascriptInterface
        fun onError(code: Int) {
            main.post {
                if (myToken != token) return@post
                Log.w("NewGen", "Trailer error $code")
                listener.onTrailerError(code)
            }
        }
    }

    private fun html(id: String, muted: Boolean) = """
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
var player, revealed=false, revealTimer;
// cc_load_policy alone does not stop auto-captions; unload the module whenever the API changes.
function noCaptions(){try{player.unloadModule('captions');player.unloadModule('cc');player.setOption('captions','track',{});}catch(x){}}
function onYouTubeIframeAPIReady(){
  player=new YT.Player('player',{
    width:'100%',height:'100%',videoId:'$id',
    // Start once in onReady, after configuring sound.
    playerVars:{autoplay:0,controls:0,disablekb:1,fs:0,rel:0,iv_load_policy:3,
      playsinline:1,cc_load_policy:0,enablejsapi:1,origin:'$ORIGIN'},
    events:{
      onReady:function(e){
        try{ if($muted){e.target.mute();}else{e.target.unMute();e.target.setVolume(100);} }catch(x){}
        NewGen.onReady();
        noCaptions(); e.target.playVideo();},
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
