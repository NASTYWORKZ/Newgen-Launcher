package com.newgen.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), TrailerPlayer.Listener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val easeOut = DecelerateInterpolator(1.6f)
    private val easeInOut = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val linear = LinearInterpolator()
    private var dp = 1f

    // views
    private lateinit var root: FrameLayout
    private lateinit var backdropA: ImageView
    private lateinit var backdropB: ImageView
    private lateinit var musicBg: ImageView
    private lateinit var trailerContainer: FrameLayout
    private lateinit var glow: ImageView
    private lateinit var scrims: List<View>
    private lateinit var uiLayer: FrameLayout
    private lateinit var infoBlock: View
    private lateinit var titleBox: View
    private lateinit var logo: ImageView
    private lateinit var titleView: TextView
    private lateinit var genreLine: TextView
    private lateinit var ratingLine: View
    private lateinit var runtimeView: TextView
    private lateinit var ratingDot: View
    private lateinit var imdbBadge: View
    private lateinit var imdbScore: TextView
    private lateinit var descView: TextView
    private lateinit var pills: View
    private lateinit var btnOpen: TextView
    private lateinit var btnTrailer: TextView
    private lateinit var rotationIndicator: View
    private lateinit var rotationFill: View
    private lateinit var row: RecyclerView
    private lateinit var drawer: FrameLayout
    private lateinit var drawerBg: ImageView
    private lateinit var grid: RecyclerView
    private lateinit var nowPlaying: View
    private lateinit var npArt: ImageView
    private lateinit var npTitle: TextView
    private lateinit var npArtist: TextView
    private lateinit var npSource: TextView
    private lateinit var npProgress: ProgressBar
    private lateinit var npTime: TextView
    private lateinit var musicView: View
    private lateinit var mvCover: ImageView
    private lateinit var mvSource: TextView
    private lateinit var mvTitle: TextView
    private lateinit var mvArtist: TextView
    private lateinit var mvProgress: ProgressBar
    private lateinit var mvElapsed: TextView
    private lateinit var mvTotal: TextView

    // collaborators
    private lateinit var showcase: ShowcaseRepository
    private lateinit var apps: AppRepository
    private lateinit var trailer: TrailerPlayer
    private lateinit var nowPlayingController: NowPlayingController
    private lateinit var rowAdapter: AppCardAdapter
    private lateinit var drawerAdapter: AppCardAdapter

    // showcase state
    private var titles: List<Title> = emptyList()
    private var index = 0
    private var frontIsA = true
    private var backdropToken = 0
    private var currentBackdrop: Drawable? = null
    private var kenBurnsDir = false
    private lateinit var kenBurnsA: ObjectAnimator
    private lateinit var kenBurnsB: ObjectAnimator
    private lateinit var rotationAnim: ObjectAnimator
    private var logoToken = 0
    private var logoJob: Job? = null
    private var loadJob: Job? = null
    private var settings = ShowcaseSettings()
    private var autoplaySkipId: String? = null

    // apps state
    private var allApps: List<AppEntry> = emptyList()
    private var favourites: MutableList<String> = mutableListOf()
    private var lastRowPosition = 0
    private var initialFocusDone = false

    // ui state
    private var drawerOpen = false
    private var started = false
    private var ambient = false
    private var ambientDesc = false // fullscreen hero with the description (Up or idle)
    private var ambientByUser = false // entered with Up: Left/Right browse titles, no music view
    private var musicMode = false
    private var swallowKeyUp = -1
    private var menu: PopupWindow? = null
    private var settingsPopup: PopupWindow? = null

    // now playing state
    private var npInfo: NowPlayingInfo? = null
    private var npArtKey: String? = null
    private var npArtBitmap: Bitmap? = null
    private var npGlowBitmap: Bitmap? = null
    private var npPlaying = false

    private val fadeUiRunnable = Runnable { fadeUi() }
    private val idleRunnable = Runnable { tryEnterAmbient() }
    private val autoplayRunnable = Runnable { tryAutoplay() }
    private val autoplayTimeout = Runnable { if (trailer.isActive && trailer.auto) step(1) }

    // A muted trailer that never starts must not stall rotation.
    private val autoplayStartTimeout = Runnable {
        if (autoplayTrailer) {
            autoplaySkipId = titles.getOrNull(index)?.id
            stopTrailer()
        }
    }
    private val applySettingsRunnable = Runnable { loadShowcase(userChange = true) }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_PACKAGE_REMOVED &&
                intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            ) return
            reloadApps()
        }
    }

    private val manualTrailer get() = trailer.isActive && !trailer.auto
    private val autoplayTrailer get() = trailer.isActive && trailer.auto

    // region lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        dp = resources.displayMetrics.density

        bindViews()
        showcase = ShowcaseRepository(this)
        apps = AppRepository(this)
        trailer = TrailerPlayer(this, trailerContainer, this)
        nowPlayingController = NowPlayingController(this, ::renderNowPlaying)
        settings = ShowcaseSettings.load(this)

        setupMotion()
        setupRow()
        setupDrawer()
        setupPills()

        root.viewTreeObserver.addOnGlobalFocusChangeListener(ViewTreeObserver.OnGlobalFocusChangeListener { _, _ ->
            updateRotation()
        })

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_EXPORTED)

        infoBlock.alpha = 0f
        reloadApps()
        loadShowcase(userChange = false)
    }

    override fun onStart() {
        super.onStart()
        started = true
        nowPlayingController.start()
        updateRotation()
        scheduleAutoplay()
    }

    override fun onResume() {
        super.onResume()
        exitAmbient(animate = false)
        playEntrance()
        resetIdle()
    }

    override fun onPause() {
        handler.removeCallbacks(idleRunnable)
        super.onPause()
    }

    override fun onStop() {
        started = false
        stopTrailer()
        handler.removeCallbacks(autoplayRunnable)
        nowPlayingController.stop()
        updateRotation()
        menu?.dismiss()
        settingsPopup?.dismiss()
        super.onStop()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(packageReceiver) }
        handler.removeCallbacksAndMessages(null)
        rotationAnim.cancel()
        kenBurnsA.cancel()
        kenBurnsB.cancel()
        trailer.stop()
        scope.cancel()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Home pressed while we are already home: reset to a calm state.
        menu?.dismiss()
        settingsPopup?.dismiss()
        if (drawerOpen) closeDrawer()
        if (manualTrailer) stopTrailer()
        focusRow()
    }

    @Deprecated("Back is handled manually: home screen ignores it")
    @SuppressLint("MissingSuperCall", "GestureBackNavigation")
    override fun onBackPressed() {
        when {
            drawerOpen -> closeDrawer()
            trailer.isActive -> {
                if (trailer.auto) autoplaySkipId = titles.getOrNull(index)?.id
                stopTrailer()
            }
            currentFocus === btnOpen || currentFocus === btnTrailer -> focusRow()
            else -> Unit // launcher: Back does nothing
        }
    }

    // endregion

    // region setup

    private fun bindViews() {
        root = findViewById(R.id.root)
        backdropA = findViewById(R.id.backdropA)
        backdropB = findViewById(R.id.backdropB)
        musicBg = findViewById(R.id.musicBg)
        trailerContainer = findViewById(R.id.trailerContainer)
        glow = findViewById(R.id.glow)
        scrims = listOf(findViewById(R.id.scrimTop), findViewById(R.id.scrimLeft), findViewById(R.id.scrimBottom))
        uiLayer = findViewById(R.id.uiLayer)
        infoBlock = findViewById(R.id.infoBlock)
        titleBox = findViewById(R.id.titleBox)
        logo = findViewById(R.id.logo)
        titleView = findViewById(R.id.title)
        genreLine = findViewById(R.id.genreLine)
        ratingLine = findViewById(R.id.ratingLine)
        runtimeView = findViewById(R.id.runtime)
        ratingDot = findViewById(R.id.ratingDot)
        imdbBadge = findViewById(R.id.imdbBadge)
        imdbScore = findViewById(R.id.imdbScore)
        descView = findViewById(R.id.description)
        pills = findViewById(R.id.pills)
        btnOpen = findViewById(R.id.btnOpen)
        btnTrailer = findViewById(R.id.btnTrailer)
        rotationIndicator = findViewById(R.id.rotationIndicator)
        rotationFill = findViewById(R.id.rotationFill)
        row = findViewById(R.id.row)
        drawer = findViewById(R.id.drawer)
        drawerBg = findViewById(R.id.drawerBg)
        grid = findViewById(R.id.grid)
        nowPlaying = findViewById(R.id.nowPlaying)
        npArt = findViewById(R.id.npArt)
        npTitle = findViewById(R.id.npTitle)
        npArtist = findViewById(R.id.npArtist)
        npSource = findViewById(R.id.npSource)
        npProgress = findViewById(R.id.npProgress)
        npTime = findViewById(R.id.npTime)
        musicView = findViewById(R.id.musicView)
        mvCover = findViewById(R.id.mvCover)
        mvSource = findViewById(R.id.mvSource)
        mvTitle = findViewById(R.id.mvTitle)
        mvArtist = findViewById(R.id.mvArtist)
        mvProgress = findViewById(R.id.mvProgress)
        mvElapsed = findViewById(R.id.mvElapsed)
        mvTotal = findViewById(R.id.mvTotal)
        npArt.clipToOutline = true
        mvCover.clipToOutline = true
    }

    private fun setupMotion() {
        // Backdrops live on hardware layers: Ken Burns and crossfades only change layer transforms/alpha.
        backdropA.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        backdropB.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        musicBg.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        kenBurnsA = kenBurnsFor(backdropA)
        kenBurnsB = kenBurnsFor(backdropB)
        rotationAnim = ObjectAnimator.ofFloat(rotationFill, View.SCALE_X, 0f, 1f).apply {
            interpolator = linear
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationStart(animation: Animator) { cancelled = false }
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) handler.post { step(1) }
                }
            })
        }
    }

    private fun kenBurnsFor(v: View) = ObjectAnimator.ofPropertyValuesHolder(
        v,
        PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, KEN_BURNS_SCALE),
        PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, KEN_BURNS_SCALE),
    ).apply { interpolator = linear }

    private fun setupRow() {
        rowAdapter = AppCardAdapter(
            drawerMode = false,
            onClick = { app, _ ->
                when (app.packageName) {
                    AppEntry.ALL_APPS -> openDrawer()
                    AppEntry.SETTINGS -> showSettings()
                    else -> launch(app.packageName)
                }
            },
            onMenu = { app, pos, v -> if (!app.isSpecial) showMenu(app, pos, v, inRow = true) },
            onFocus = { lastRowPosition = it },
        )
        row.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        row.adapter = rowAdapter
        row.itemAnimator?.changeDuration = 0
        row.setHasFixedSize(true)
    }

    private fun setupDrawer() {
        drawerAdapter = AppCardAdapter(
            drawerMode = true,
            onClick = { app, _ -> launch(app.packageName) },
            onMenu = { app, pos, v -> showMenu(app, pos, v, inRow = false) },
        )
        grid.layoutManager = GridLayoutManager(this, 6)
        grid.adapter = drawerAdapter
        grid.itemAnimator = null
    }

    private fun setupPills() {
        btnOpen.setOnClickListener { openInNuvio() }
        btnTrailer.setOnClickListener {
            when {
                autoplayTrailer -> {
                    // Autoplaying muted: TRAILER turns it into a normal trailer with sound.
                    trailer.unmute()
                    handler.removeCallbacks(autoplayTimeout)
                    btnTrailer.setText(R.string.stop)
                    scheduleUiFade()
                }
                trailer.isActive -> stopTrailer()
                else -> startTrailer()
            }
        }
    }

    /** Small fade helper that resets ViewPropertyAnimator's sticky delay/interpolator. */
    private fun View.fadeTo(alpha: Float, duration: Long, delay: Long = 0): android.view.ViewPropertyAnimator =
        animate().alpha(alpha).setDuration(duration).setStartDelay(delay).setInterpolator(easeOut)

    // endregion

    // region keys

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        // Media and volume keys pass straight through (to the media session / system), even in ambient mode.
        if (code in PASS_THROUGH_KEYS) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) resetIdle()
        if (ambient) {
            // Fullscreen hero (entered with Up) or fullscreen clicked trailer: Left/Right browse titles
            // without leaving it; a clicked trailer moves on to that title's trailer.
            val browse = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else 0
            if ((ambientByUser || manualTrailer) && browse != 0) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val playTrailer = manualTrailer
                    step(browse)
                    if (playTrailer) startTrailer()
                }
                return true
            }
            // The first key only wakes the UI; focus stays where it was.
            if (event.action == KeyEvent.ACTION_DOWN) {
                swallowKeyUp = code
                exitAmbient(animate = true)
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_UP && code == swallowKeyUp) {
            swallowKeyUp = -1
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0 && code == swallowKeyUp) return true
        if (manualTrailer && code != KeyEvent.KEYCODE_BACK) scheduleUiFade()
        if (event.action == KeyEvent.ACTION_DOWN && !drawerOpen) {
            val f = currentFocus
            if (f === btnOpen || f === btnTrailer) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (f === btnOpen) { step(-1); return true }
                    KeyEvent.KEYCODE_DPAD_RIGHT ->
                        if (f === btnTrailer || !btnTrailer.isVisible) { step(1); return true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { focusRow(); return true }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        // Up past the pills: fullscreen backdrop, logo + info + description bottom-left.
                        if (titles.isNotEmpty() && !manualTrailer) enterAmbient(showDesc = true, byUser = true)
                        return true
                    }
                }
            } else if (f != null && isInRow(f)) {
                val holder = row.findContainingViewHolder(f)
                val pos = holder?.bindingAdapterPosition ?: -1
                when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (titles.isNotEmpty()) { lastRowPosition = maxOf(pos, 0); btnOpen.requestFocus() }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> return true
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (pos == 0) return true
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (pos == rowAdapter.itemCount - 1) return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isInRow(v: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === row) return true
            p = p.parent as? View
        }
        return false
    }

    private fun focusRow() {
        val pos = lastRowPosition.coerceIn(0, maxOf(rowAdapter.itemCount - 1, 0))
        val vh = row.findViewHolderForAdapterPosition(pos)
        if (vh != null) {
            vh.itemView.requestFocus()
        } else {
            row.scrollToPosition(pos)
            row.post { row.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        }
    }

    // endregion

    // region entrance + ambient

    /** Row slides up and fades in, info block fades in (Home pressed / back from an app). */
    private fun playEntrance() {
        row.animate().cancel()
        row.alpha = 0f
        row.translationY = 24 * dp
        row.animate().alpha(1f).translationY(0f).setDuration(ENTRANCE_MS).setStartDelay(60).setInterpolator(easeOut).start()
        if (titles.isNotEmpty()) {
            infoBlock.alpha = 0f
            infoBlock.fadeTo(1f, ENTRANCE_MS).start()
        }
    }

    private fun resetIdle() {
        handler.removeCallbacks(idleRunnable)
        handler.postDelayed(idleRunnable, IDLE_MS)
    }

    private fun tryEnterAmbient() {
        val busy = !started || drawerOpen || menu != null || settingsPopup != null || manualTrailer || titles.isEmpty()
        if (busy || ambient) { resetIdle(); return }
        enterAmbient(showDesc = true) // idle screensaver: same fullscreen hero as Up, titles keep rotating
    }

    private fun enterAmbient(showDesc: Boolean = false, byUser: Boolean = false) {
        ambient = true
        ambientDesc = showDesc
        ambientByUser = byUser
        row.animate().alpha(0f).translationY(24 * dp).setDuration(AMBIENT_MS).setStartDelay(0).setInterpolator(easeInOut).start()
        descView.fadeTo(if (showDesc) 1f else 0f, AMBIENT_MS).start()
        pills.fadeTo(0f, AMBIENT_MS).start()
        retargetAmbientInfo(AMBIENT_MOVE_MS)
        updateMusicMode()
    }

    /** Logo + meta lines slide to the bottom-left margin at 80% scale. */
    private fun retargetAmbientInfo(duration: Long) {
        if (!ambient) return
        val anchor = listOfNotNull(descView.takeIf { ambientDesc }, ratingLine, genreLine, titleBox).first { it.isVisible }
        infoBlock.pivotX = 0f
        infoBlock.pivotY = anchor.bottom.toFloat()
        val target = (root.height - 48 * dp) - (infoBlock.top + anchor.bottom)
        infoBlock.animate().translationY(target).scaleX(AMBIENT_SCALE).scaleY(AMBIENT_SCALE)
            .setDuration(duration).setStartDelay(0).setInterpolator(easeInOut).start()
    }

    private fun exitAmbient(animate: Boolean) {
        if (!ambient) return
        ambient = false
        ambientDesc = false
        ambientByUser = false
        setMusicMode(false, animate)
        val d = if (animate) ENTRANCE_MS else 0L
        row.animate().alpha(1f).translationY(0f).setDuration(d).setStartDelay(0).setInterpolator(easeOut).start()
        descView.fadeTo(1f, d).start()
        pills.fadeTo(1f, d).start()
        infoBlock.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(d).setStartDelay(0).setInterpolator(easeOut).start()
        resetIdle()
        scheduleUiFade() // a clicked trailer drops back to the logo view after a while
    }

    private fun updateMusicMode() {
        setMusicMode(ambient && !ambientByUser && npPlaying && settings.musicView && !trailer.isActive, animate = true)
    }

    private fun setMusicMode(on: Boolean, animate: Boolean) {
        if (on == musicMode) return
        musicMode = on
        val d = if (animate) 900L else 0L
        if (on) {
            npArtBitmap?.let { bmp -> runCatching { Visuals.blur(bmp) }.getOrNull()?.let(musicBg::setImageBitmap) }
            musicBg.setColorFilter(Color.argb(115, 0, 0, 0), PorterDuff.Mode.SRC_ATOP)
            musicBg.visibility = View.VISIBLE
            musicBg.fadeTo(1f, d).start()
            musicView.visibility = View.VISIBLE
            musicView.alpha = 0f
            musicView.translationY = 16 * dp
            musicView.animate().alpha(1f).translationY(0f).setDuration(if (animate) 700L else 0L)
                .setStartDelay(if (animate) 250L else 0L).setInterpolator(easeOut).start()
            infoBlock.fadeTo(0f, if (animate) 400L else 0L).start()
        } else {
            musicBg.fadeTo(0f, d).withEndAction { if (!musicMode) musicBg.visibility = View.GONE }.start()
            musicView.fadeTo(0f, if (animate) 300L else 0L)
                .withEndAction { if (!musicMode) musicView.visibility = View.GONE }.start()
            infoBlock.fadeTo(1f, if (animate) 500L else 0L).start()
        }
        updateNowPlayingWidget()
        updateGlow()
    }

    // endregion

    // region showcase

    /** Shows the cached list for the current selection, then refreshes it from Cinemeta. */
    private fun loadShowcase(userChange: Boolean) {
        loadJob?.cancel()
        val sel = settings
        loadJob = scope.launch {
            val cached = showcase.loadCache(sel)
            if (cached.isNotEmpty()) setTitles(cached, replace = userChange)
            val fresh = runCatching { showcase.fetch(sel) }.getOrDefault(emptyList())
            if (sel.catalogKey() != settings.catalogKey()) return@launch
            when {
                fresh.isNotEmpty() -> setTitles(fresh, replace = userChange && cached.isEmpty())
                // Nothing for this selection: keep the previous list on screen.
                cached.isEmpty() && userChange ->
                    Toast.makeText(this@MainActivity, "Nothing found", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setTitles(list: List<Title>, replace: Boolean = false) {
        if (titles.isEmpty() || replace) {
            val wasEmpty = titles.isEmpty()
            if (trailer.isActive) stopTrailer()
            titles = list
            index = 0
            showTitle(first = wasEmpty)
            restartRotation()
        } else {
            val currentId = titles.getOrNull(index)?.id
            titles = list
            index = list.indexOfFirst { it.id == currentId }.takeIf { it >= 0 } ?: (index % list.size)
            updateTrailerButton()
            updateRotation()
        }
    }

    private fun step(dir: Int) {
        if (titles.isEmpty()) return
        if (trailer.isActive) stopTrailer()
        index = (index + dir).mod(titles.size)
        showTitle(first = false)
        restartRotation()
    }

    // Rotation is driven by the indicator animation: when the line fills, the next title shows.

    private fun rotationShouldRun(): Boolean {
        val pillsFocused = currentFocus === btnOpen || currentFocus === btnTrailer
        return started && titles.size > 1 && !trailer.isActive && !pillsFocused && !drawerOpen
    }

    /**
     * Animator durations are multiplied by the system animator scale (0.5 on this Shield). Rotation and Ken Burns
     * are wall-clock timings, so compensate. Returns null when animations are disabled (scale 0).
     */
    private fun wallClock(ms: Long): Long? {
        val scale = android.animation.ValueAnimator.getDurationScale()
        return if (scale > 0f) (ms / scale).toLong() else null
    }

    // Fallback when animator scale is 0: plain timer, no indicator.
    private val rotationFallback = Runnable { step(1) }

    private fun restartRotation() {
        rotationAnim.cancel()
        handler.removeCallbacks(rotationFallback)
        rotationFill.scaleX = 0f
        val duration = wallClock(settings.intervalSec * 1000L)
        rotationIndicator.isVisible = titles.size > 1 && duration != null
        if (titles.size <= 1) return
        if (duration == null) {
            if (rotationShouldRun()) handler.postDelayed(rotationFallback, settings.intervalSec * 1000L)
            return
        }
        rotationAnim.duration = duration
        rotationAnim.start()
        if (!rotationShouldRun()) rotationAnim.pause()
    }

    private fun updateRotation() {
        if (!::rotationAnim.isInitialized) return
        if (wallClock(1000L) == null) {
            handler.removeCallbacks(rotationFallback)
            if (rotationShouldRun()) handler.postDelayed(rotationFallback, settings.intervalSec * 1000L)
            return
        }
        if (!rotationAnim.isStarted) {
            if (titles.size > 1) restartRotation()
            return
        }
        val run = rotationShouldRun()
        if (run && rotationAnim.isPaused) rotationAnim.resume()
        else if (!run && !rotationAnim.isPaused) rotationAnim.pause()
    }

    private fun showTitle(first: Boolean) {
        val t = titles.getOrNull(index) ?: return
        loadBackdrop(t.background)
        handler.removeCallbacks(autoplayRunnable)
        scheduleAutoplay()
        val parts = listOf(titleBox, genreLine, ratingLine, descView)
        if (first) {
            bindInfo(t)
            updateTrailerButton()
            infoBlock.fadeTo(1f, 400).start()
        } else {
            // Out: fade + drift 8dp down. In: staggered fade from 8dp above.
            parts.forEach { v ->
                v.animate().cancel()
                v.animate().alpha(0f).translationY(8 * dp).setDuration(OUT_MS).setStartDelay(0)
                    .setInterpolator(easeInOut).start()
            }
            handler.postDelayed({
                if (titles.getOrNull(index) !== t) return@postDelayed
                bindInfo(t)
                updateTrailerButton()
                parts.forEachIndexed { i, v ->
                    v.translationY = -8 * dp
                    val target = if (ambient && !ambientDesc && (v === descView)) 0f else 1f
                    v.animate().alpha(target).translationY(0f).setDuration(IN_MS).setStartDelay(i * STAGGER_MS)
                        .setInterpolator(easeOut).start()
                }
                if (ambient) infoBlock.post { retargetAmbientInfo(400) }
            }, OUT_MS + 10)
        }
        // Preload the next backdrop + logo so the crossfade is instant.
        titles.getOrNull((index + 1) % titles.size)?.let {
            imageLoader.enqueue(ImageRequest.Builder(this).data(it.background).allowHardware(false).build())
            it.logo?.let { url -> imageLoader.enqueue(ImageRequest.Builder(this).data(url).allowHardware(false).build()) }
        }
    }

    /** Nuvio-style hero: logo (text fallback), "genres  •  year", "RUNTIME  •  [IMDb] 7.8", description. */
    private fun bindInfo(t: Title) {
        val token = ++logoToken
        logoJob?.cancel()
        titleView.text = t.name
        logo.setImageDrawable(null)
        val showText = {
            logo.visibility = View.INVISIBLE
            titleView.visibility = View.VISIBLE
        }
        if (t.logo == null) {
            showText()
        } else {
            titleView.visibility = View.INVISIBLE
            logo.visibility = View.INVISIBLE
            imageLoader.enqueue(
                ImageRequest.Builder(this).data(t.logo).allowHardware(false)
                    .target(
                        onSuccess = { d ->
                            val bmp = (d as? BitmapDrawable)?.bitmap
                            if (token != logoToken) return@target
                            if (bmp == null) { showLogo(d, 0); return@target }
                            logoJob = scope.launch {
                                val processed = withContext(Dispatchers.Default) {
                                    runCatching { Visuals.logoWithShadow(bmp) }.getOrNull()
                                }
                                if (token != logoToken) return@launch
                                if (processed == null) showLogo(d, 0)
                                else showLogo(BitmapDrawable(resources, processed.bitmap), processed.pad)
                            }
                        },
                        onError = { if (token == logoToken) showText() },
                    ).build()
            )
        }
        genreLine.text = t.genreLine()
        genreLine.isVisible = genreLine.text.isNotBlank()
        val rt = if (t.isSeries) listOf("SERIES", t.runtimeLabel()).filter { it.isNotBlank() }.joinToString("  ·  ")
        else t.runtimeLabel()
        runtimeView.text = rt
        runtimeView.isVisible = rt.isNotBlank()
        val hasRating = t.rating.isNotBlank()
        imdbBadge.isVisible = hasRating
        imdbScore.isVisible = hasRating
        imdbScore.text = t.rating
        ratingDot.isVisible = hasRating && rt.isNotBlank()
        ratingLine.isVisible = hasRating || rt.isNotBlank()
        descView.text = t.description
        descView.isVisible = t.description.isNotBlank()
    }

    /** Shows the (shadow-padded) logo, shifting it so the visible glyphs stay on the 48dp margin. */
    private fun showLogo(d: Drawable, pad: Int) {
        logo.setImageDrawable(d)
        logo.alpha = 0f
        logo.visibility = View.VISIBLE
        titleView.visibility = View.INVISIBLE
        logo.post {
            val scale = if (d.intrinsicWidth > 0) logo.width.toFloat() / d.intrinsicWidth else 0f
            logo.translationX = -pad * scale
            logo.translationY = pad * scale
            logo.fadeTo(1f, 250).start()
        }
    }

    private fun updateTrailerButton() {
        val has = titles.getOrNull(index)?.trailer != null
        if (!has && btnTrailer.isFocused) btnOpen.requestFocus()
        btnTrailer.isVisible = has
        btnTrailer.setText(if (manualTrailer) R.string.stop else R.string.trailer)
    }

    private fun loadBackdrop(url: String) {
        val token = ++backdropToken
        val req = ImageRequest.Builder(this)
            .data(url)
            .allowHardware(false)
            .target(onSuccess = { d -> if (token == backdropToken) crossfadeBackdrop(d) })
            .build()
        imageLoader.enqueue(req)
    }

    private fun crossfadeBackdrop(d: Drawable) {
        currentBackdrop = d
        val front = if (frontIsA) backdropA else backdropB
        val back = if (frontIsA) backdropB else backdropA
        val backKb = if (frontIsA) kenBurnsB else kenBurnsA
        val frontKb = if (frontIsA) kenBurnsA else kenBurnsB
        back.setImageDrawable(d)
        back.animate().cancel()
        front.animate().cancel()
        back.bringToFront()
        musicBg.bringToFront()
        trailerContainer.bringToFront()

        // Slow Ken Burns: 1.00 -> 1.06 over the display time, alternating the drift direction.
        backKb.cancel()
        back.scaleX = 1f
        back.scaleY = 1f
        kenBurnsDir = !kenBurnsDir
        back.pivotX = root.width * (if (kenBurnsDir) 0.25f else 0.75f)
        back.pivotY = root.height * 0.4f
        wallClock(settings.intervalSec * 1000L + BACKDROP_FADE_MS + 2_000L)?.let {
            backKb.duration = it
            backKb.start()
        }

        back.alpha = 0f
        back.animate().alpha(1f).setDuration(BACKDROP_FADE_MS).setStartDelay(0).setInterpolator(easeInOut)
            .withEndAction {
                front.alpha = 0f
                frontKb.cancel()
            }.start()
        frontIsA = !frontIsA
    }

    private fun openInNuvio() {
        val t = titles.getOrNull(index)
        if (t != null) {
            // Verified on device: nuvio://detail/{movie|series}/{imdbId} opens the title's detail page.
            val deep = Intent(Intent.ACTION_VIEW, Uri.parse("nuvio://detail/${t.type}/${t.id}"))
                .setPackage(NUVIO).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(deep); return
            } catch (_: ActivityNotFoundException) {
            } catch (e: SecurityException) {
                Log.w(TAG, "deep link failed", e)
            }
        }
        launch(NUVIO)
    }

    // endregion

    // region trailer

    private fun startTrailer() {
        val id = titles.getOrNull(index)?.trailer ?: return
        handler.removeCallbacks(autoplayRunnable)
        trailer.play(id)
        btnTrailer.setText(R.string.stop)
        updateRotation()
        updateGlow()
    }

    private fun scheduleAutoplay() {
        handler.removeCallbacks(autoplayRunnable)
        if (settings.autoplayTrailers) handler.postDelayed(autoplayRunnable, AUTOPLAY_DELAY_MS)
    }

    /** Muted autoplay after a title has been on screen for a few seconds. Never while music plays. */
    private fun tryAutoplay() {
        if (!settings.autoplayTrailers || trailer.isActive) return
        val t = titles.getOrNull(index) ?: return
        val id = t.trailer ?: return
        if (t.id == autoplaySkipId) return
        if (!started || drawerOpen || menu != null || settingsPopup != null || npPlaying) {
            scheduleAutoplay() // try again shortly
            return
        }
        trailer.play(id, muted = !settings.autoplaySound, auto = true)
        handler.removeCallbacks(autoplayTimeout)
        handler.postDelayed(autoplayTimeout, AUTOPLAY_MAX_MS)
        handler.removeCallbacks(autoplayStartTimeout)
        handler.postDelayed(autoplayStartTimeout, AUTOPLAY_START_TIMEOUT_MS)
        updateRotation()
        updateGlow()
    }

    private fun stopTrailer() {
        if (!trailer.isActive) return
        trailer.stop()
        btnTrailer.setText(R.string.trailer)
        handler.removeCallbacks(fadeUiRunnable)
        handler.removeCallbacks(autoplayTimeout)
        handler.removeCallbacks(autoplayStartTimeout)
        showUi()
        updateRotation()
        updateGlow()
    }

    override fun onTrailerPlaying() {
        handler.removeCallbacks(autoplayStartTimeout)
        trailerContainer.fadeTo(1f, 600).start()
        if (!trailer.auto) scheduleUiFade()
    }

    override fun onTrailerEnded() {
        if (trailer.auto) step(1) else stopTrailer()
    }

    override fun onTrailerError(code: Int) {
        val wasMuted = trailer.auto
        autoplaySkipId = titles.getOrNull(index)?.id
        stopTrailer()
        if (!wasMuted) Toast.makeText(this, "Trailer unavailable", Toast.LENGTH_SHORT).show()
    }

    private fun scheduleUiFade() {
        handler.removeCallbacks(fadeUiRunnable)
        if (manualTrailer) handler.postDelayed(fadeUiRunnable, UI_FADE_DELAY_MS)
    }

    /** Clicked trailer: same look as autoplay ambient, the logo + info sit bottom-left over the video. */
    private fun fadeUi() {
        if (!manualTrailer || drawerOpen || menu != null || settingsPopup != null || ambient) return
        enterAmbient()
    }

    private fun showUi() {
        uiLayer.fadeTo(1f, 220).start()
        scrims.forEach { it.fadeTo(1f, 220).start() }
    }

    // endregion

    // region apps

    private fun reloadApps() {
        scope.launch {
            val (list, favs) = withContext(Dispatchers.IO) {
                val l = apps.loadApps()
                val f = apps.favourites()
                val installed = l.mapTo(HashSet()) { it.packageName }
                val pruned = f.filter { it in installed }.toMutableList()
                if (pruned.size != f.size) apps.saveFavourites(pruned)
                l to pruned
            }
            allApps = list
            favourites = favs
            refreshRow()
            if (drawerOpen) drawerAdapter.submit(allApps)
            if (!initialFocusDone) {
                initialFocusDone = true
                row.post { focusRow() }
            }
        }
    }

    private fun refreshRow() {
        val byPkg = allApps.associateBy { it.packageName }
        val entries = favourites.mapNotNull { byPkg[it] } +
            AppEntry(AppEntry.ALL_APPS, getString(R.string.all_apps), null, null) +
            AppEntry(AppEntry.SETTINGS, getString(R.string.background), null, null)
        rowAdapter.submit(entries)
    }

    private fun launch(pkg: String) {
        val intent = apps.launchIntent(pkg) ?: return
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "launch failed for $pkg", e)
        }
    }

    private fun openDrawer() {
        if (drawerOpen) return
        drawerOpen = true
        menu?.dismiss()
        if (autoplayTrailer) stopTrailer()
        updateRotation()
        drawerBg.setImageBitmap(blurredBackdrop())
        drawerAdapter.submit(allApps)
        grid.scrollToPosition(0)
        uiLayer.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        drawer.visibility = View.VISIBLE
        drawer.alpha = 0f
        drawer.fadeTo(1f, 240).withEndAction(null).start()
        grid.post { grid.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() ?: grid.requestFocus() }
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        menu?.dismiss()
        uiLayer.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        lastRowPosition = rowAdapter.itemCount - 2
        focusRow()
        drawer.fadeTo(0f, 200).withEndAction {
            if (!drawerOpen) {
                drawer.visibility = View.GONE
                drawerBg.setImageDrawable(null)
            }
        }.start()
        updateRotation()
    }

    private fun blurredBackdrop(): Bitmap? {
        val src = (currentBackdrop as? BitmapDrawable)?.bitmap ?: return null
        return runCatching {
            val small = Bitmap.createScaledBitmap(src, 48, 27, true)
            val mid = Bitmap.createScaledBitmap(small, 192, 108, true)
            Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(mid, 32, 18, true), 160, 90, true)
        }.getOrNull()
    }

    // endregion

    // region popup menu

    private fun showMenu(app: AppEntry, pos: Int, anchor: View, inRow: Boolean) {
        menu?.dismiss()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.menu_bg)
            val p = (6 * dp).toInt()
            setPadding(p, p, p, p)
        }
        val popup = PopupWindow(box, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        fun item(textRes: Int, action: () -> Unit) {
            box.addView(TextView(this).apply {
                setText(textRes)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColorStateList(context, R.color.pill_text))
                background = ContextCompat.getDrawable(context, R.drawable.menu_item_bg)
                minWidth = (190 * dp).toInt()
                setPadding((16 * dp).toInt(), (9 * dp).toInt(), (16 * dp).toInt(), (9 * dp).toInt())
                isFocusable = true
                isClickable = true
                setOnClickListener { popup.dismiss(); action() }
            })
        }
        val pkg = app.packageName
        val isFav = pkg in favourites
        if (isFav) item(R.string.remove_fav) { removeFavourite(pkg, if (inRow) pos else -1) }
        else item(R.string.add_fav) { addFavourite(pkg) }
        if (inRow) {
            if (pos > 0) item(R.string.move_left) { moveFavourite(pos, pos - 1) }
            if (pos < favourites.size - 1) item(R.string.move_right) { moveFavourite(pos, pos + 1) }
        }
        item(R.string.app_info) {
            startSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
        }
        item(R.string.uninstall) {
            @Suppress("DEPRECATION")
            startSafely(Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.fromParts("package", pkg, null)))
        }

        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.elevation = 24 * dp
        popup.animationStyle = android.R.style.Animation_Dialog
        popup.setOnDismissListener { if (menu === popup) menu = null; resetIdle() }

        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val w = box.measuredWidth
        val h = box.measuredHeight
        val card = anchor.findViewById<View>(R.id.card) ?: anchor
        val loc = IntArray(2).also { card.getLocationOnScreen(it) }
        val margin = (24 * dp).toInt()
        val gap = (16 * dp).toInt()
        val x = (loc[0] + card.width / 2 - w / 2).coerceIn(margin, maxOf(margin, root.width - w - margin))
        var y = loc[1] - h - gap
        if (y < margin) y = loc[1] + card.height + gap
        menu = popup
        popup.showAtLocation(root, Gravity.NO_GRAVITY, x, y)
        box.getChildAt(0)?.requestFocus()
    }

    private fun startSafely(intent: Intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "cannot start $intent", e)
        }
    }

    private fun addFavourite(pkg: String) {
        if (pkg in favourites) return
        favourites.add(pkg)
        apps.saveFavourites(favourites)
        refreshRow()
    }

    private fun removeFavourite(pkg: String, rowPos: Int) {
        favourites.remove(pkg)
        apps.saveFavourites(favourites)
        refreshRow()
        if (rowPos >= 0 && !drawerOpen) {
            lastRowPosition = rowPos.coerceAtMost(rowAdapter.itemCount - 1)
            row.post { focusRow() }
        }
    }

    private fun moveFavourite(from: Int, to: Int) {
        if (from !in favourites.indices || to !in favourites.indices) return
        favourites.add(to, favourites.removeAt(from))
        apps.saveFavourites(favourites)
        rowAdapter.move(from, to)
        lastRowPosition = to
        row.post {
            row.scrollToPosition(to)
            row.post { focusRow() }
        }
    }

    // endregion

    // region settings

    /** Centred settings overlay over a 50% scrim, same visual language as the long-press menu. */
    private fun showSettings() {
        menu?.dismiss()
        settingsPopup?.dismiss()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.menu_bg)
            val p = (8 * dp).toInt()
            setPadding(p, p, p, p)
        }
        fun header(text: String) {
            box.addView(TextView(this).apply {
                this.text = text
                letterSpacing = 0.14f
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                setTextColor(0x80FFFFFF.toInt())
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                val top = if (box.childCount == 0) 6 else 14
                setPadding((14 * dp).toInt(), (top * dp).toInt(), 0, (6 * dp).toInt())
            })
        }
        val refreshers = mutableListOf<() -> Unit>()
        var firstOption: View? = null
        fun option(label: String, value: () -> String, enabled: () -> Boolean, cycle: (Int) -> Unit) {
            val valueView = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(ContextCompat.getColorStateList(context, R.color.pill_text))
                gravity = Gravity.END
                isDuplicateParentStateEnabled = true
                layoutParams = LinearLayout.LayoutParams((160 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.menu_item_bg)
                setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (9 * dp).toInt())
                isFocusable = true
                isClickable = true
                addView(TextView(context).apply {
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(ContextCompat.getColorStateList(context, R.color.menu_label))
                    isDuplicateParentStateEnabled = true
                    layoutParams = LinearLayout.LayoutParams((130 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
                })
                addView(valueView)
            }
            val refresh = {
                val on = enabled()
                rowView.isFocusable = on
                rowView.alpha = if (on) 1f else 0.35f
                valueView.text = if (on) "‹  ${value()}  ›" else value()
            }
            refreshers += refresh
            rowView.setOnClickListener { cycle(1); refreshers.forEach { it() } }
            rowView.setOnKeyListener { _, keyCode, event ->
                val dir = when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> -1
                    KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                    else -> return@setOnKeyListener false
                }
                if (event.action == KeyEvent.ACTION_DOWN) { cycle(dir); refreshers.forEach { it() } }
                true
            }
            box.addView(rowView)
            if (firstOption == null) firstOption = rowView
            refresh()
        }

        fun <T> next(list: List<T>, cur: T, dir: Int): T = list[(list.indexOf(cur).coerceAtLeast(0) + dir).mod(list.size)]

        header("BACKGROUND")
        option("Show", { settings.show.label }, { true }) { dir ->
            changeSettings(settings.copy(show = next(ShowcaseSettings.Show.entries, settings.show, dir)))
        }
        option("List", { settings.list.label }, { true }) { dir ->
            changeSettings(settings.copy(list = next(ShowcaseSettings.ListKind.entries, settings.list, dir)))
        }
        option("Genre", {
            if (!settings.genreApplies) "By year" else settings.genre ?: "Any"
        }, { settings.genreApplies }) { dir ->
            changeSettings(settings.copy(genre = next(settings.genreOptions(), settings.genre, dir)))
        }
        option("Change every", { "${settings.intervalSec}s" }, { true }) { dir ->
            changeSettings(settings.copy(intervalSec = next(ShowcaseSettings.INTERVALS, settings.intervalSec, dir)))
        }
        header("PLAYBACK")
        option("Trailers", {
            if (!settings.autoplayTrailers) "Manual" else if (settings.autoplaySound) "Autoplay with sound" else "Autoplay muted"
        }, { true }) { dir ->
            val cur = if (!settings.autoplayTrailers) 0 else if (settings.autoplaySound) 2 else 1
            val n = (cur + (if (dir < 0) -1 else 1)).mod(3)
            changeSettings(settings.copy(autoplayTrailers = n != 0, autoplaySound = n == 2))
        }
        option("When music plays", { if (settings.musicView) "Music view" else "Keep movies" }, { true }) { _ ->
            changeSettings(settings.copy(musicView = !settings.musicView))
        }

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x80000000.toInt())
            addView(box, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER,
            ))
        }
        val popup = PopupWindow(scrim, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.animationStyle = android.R.style.Animation_Dialog
        popup.isClippingEnabled = false
        popup.setOnDismissListener {
            if (settingsPopup === popup) settingsPopup = null
            if (!musicMode) infoBlock.fadeTo(1f, 250).start()
            resetIdle()
            updateRotation()
        }
        settingsPopup = popup
        if (autoplayTrailer) stopTrailer()
        // Keep the centred panel clear of the description underneath.
        infoBlock.fadeTo(0.12f, 200).start()
        popup.showAtLocation(root, Gravity.CENTER, 0, 0)
        firstOption?.requestFocus()
    }

    private fun changeSettings(new: ShowcaseSettings) {
        val s = new.sanitized()
        val old = settings
        settings = s
        s.save(this)
        if (s.catalogKey() != old.catalogKey()) {
            // Debounce so cycling through genres doesn't fire a request per step.
            handler.removeCallbacks(applySettingsRunnable)
            handler.postDelayed(applySettingsRunnable, 600)
        }
        if (s.intervalSec != old.intervalSec) restartRotation()
        if (s.autoplayTrailers != old.autoplayTrailers || s.autoplaySound != old.autoplaySound) {
            if (autoplayTrailer) stopTrailer()
            if (s.autoplayTrailers) { autoplaySkipId = null; scheduleAutoplay() }
            else if (autoplayTrailer) stopTrailer()
        }
        if (s.musicView != old.musicView) updateMusicMode()
    }

    // endregion

    // region now playing

    private fun renderNowPlaying(info: NowPlayingInfo?) {
        npInfo = info
        if (info == null) {
            npPlaying = false
            npArtKey = null
            npArtBitmap = null
            npGlowBitmap = null
            updateMusicMode()
            updateNowPlayingWidget()
            updateGlow()
            return
        }
        npTitle.text = info.title
        npArtist.text = info.artist
        npArtist.isVisible = info.artist.isNotBlank()
        npSource.text = info.source
        mvTitle.text = info.title
        mvArtist.text = info.artist
        mvSource.text = info.source
        if (info.durationMs > 0) {
            val p = (info.positionMs * 1000 / info.durationMs).toInt()
            npProgress.visibility = View.VISIBLE
            npProgress.progress = p
            mvProgress.visibility = View.VISIBLE
            mvProgress.progress = p
            npTime.text = "${fmt(info.positionMs)} / ${fmt(info.durationMs)}"
            mvElapsed.text = fmt(info.positionMs)
            mvTotal.text = fmt(info.durationMs)
        } else {
            npProgress.visibility = View.INVISIBLE
            mvProgress.visibility = View.INVISIBLE
            npTime.text = fmt(info.positionMs)
            mvElapsed.text = fmt(info.positionMs)
            mvTotal.text = ""
        }
        val wasPlaying = npPlaying
        npPlaying = info.playing
        if (npPlaying && !wasPlaying && autoplayTrailer) stopTrailer()

        val key = "${info.title}|${info.artist}|${info.artUri}|${info.artBitmap?.generationId}"
        if (key != npArtKey) {
            npArtKey = key
            when {
                info.artBitmap != null -> setArt(info.artBitmap)
                info.artUri != null -> imageLoader.enqueue(
                    ImageRequest.Builder(this).data(info.artUri).allowHardware(false)
                        .target(
                            onSuccess = { d -> if (npArtKey == key) setArt((d as? BitmapDrawable)?.bitmap, d) },
                            onError = { if (npArtKey == key) setArt(null) },
                        ).build()
                )
                else -> setArt(null)
            }
        }
        updateMusicMode()
        updateNowPlayingWidget()
        updateGlow()
    }

    /** The small top-right widget: visible while something plays, hidden while the music view is shown. */
    private fun updateNowPlayingWidget() {
        val show = npInfo != null && !musicMode
        if (show && !nowPlaying.isVisible) {
            nowPlaying.visibility = View.VISIBLE
            nowPlaying.alpha = 0f
            nowPlaying.fadeTo(1f, 250).start()
        } else if (!show && nowPlaying.isVisible && nowPlaying.alpha > 0f) {
            nowPlaying.fadeTo(0f, 250).withEndAction {
                if (npInfo == null || musicMode) nowPlaying.visibility = View.GONE
            }.start()
        }
    }

    private fun setArt(bitmap: Bitmap?, drawable: Drawable? = null) {
        when {
            drawable != null -> { npArt.setImageDrawable(drawable); mvCover.setImageDrawable(drawable) }
            bitmap != null -> { npArt.setImageBitmap(bitmap); mvCover.setImageBitmap(bitmap) }
            else -> { npArt.setImageDrawable(null); mvCover.setImageDrawable(null) }
        }
        npArtBitmap = bitmap
        npGlowBitmap = bitmap?.let { runCatching { Visuals.cornerGlow(it) }.getOrNull() }
        glow.setImageBitmap(npGlowBitmap)
        if (musicMode) {
            bitmap?.let { b -> runCatching { Visuals.blur(b) }.getOrNull()?.let(musicBg::setImageBitmap) }
        }
        updateGlow()
    }

    private fun updateGlow() {
        val show = npPlaying && npGlowBitmap != null && !trailer.isActive && !musicMode
        val target = if (show) GLOW_ALPHA else 0f
        if (glow.alpha != target) glow.fadeTo(target, 800).start()
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }

    // endregion

    companion object {
        private const val TAG = "NewGen"
        private const val NUVIO = "com.nuvio.tv"
        private const val BACKDROP_FADE_MS = 900L
        private const val KEN_BURNS_SCALE = 1.06f
        private const val UI_FADE_DELAY_MS = 3_500L
        private const val GLOW_ALPHA = 0.45f
        private const val OUT_MS = 180L
        private const val IN_MS = 320L
        private const val STAGGER_MS = 60L
        private const val ENTRANCE_MS = 350L
        private const val IDLE_MS = 30_000L
        private const val AMBIENT_MS = 600L
        private const val AMBIENT_MOVE_MS = 900L
        private const val AMBIENT_SCALE = 0.8f
        private const val AUTOPLAY_DELAY_MS = 4_000L
        private const val AUTOPLAY_MAX_MS = 60_000L
        private const val AUTOPLAY_START_TIMEOUT_MS = 15_000L

        // KeyEvent.isMediaSessionKey() is not available on API 30, so list them explicitly.
        private val PASS_THROUGH_KEYS = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MUTE, KeyEvent.KEYCODE_MEDIA_RECORD,
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        )
    }
}
