package com.newgen.launcher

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
import android.os.SystemClock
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
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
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
    private lateinit var metadata: View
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
    private lateinit var fullscreenHint: TextView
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
    private var backdropRequest: coil.request.Disposable? = null
    private var currentBackdrop: Drawable? = null
    private var kenBurnsDir = false
    private lateinit var kenBurnsA: ObjectAnimator
    private lateinit var kenBurnsB: ObjectAnimator
    private lateinit var rotationAnim: ObjectAnimator
    private val rotation = ShowcaseRotation()
    private var resumed = false
    private var hasResumed = false
    private var logoToken = 0
    private var logoRequest: coil.request.Disposable? = null
    private var nextBackdrop: coil.request.Disposable? = null
    private var nextLogo: coil.request.Disposable? = null
    private val logoCache = object : android.util.LruCache<String, Visuals.Logo>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Visuals.Logo) = value.bitmap.allocationByteCount
    }
    private var logoJob: Job? = null
    private var loadJob: Job? = null
    private var settings = ShowcaseSettings()
    private val diagnostics = PlaybackDiagnostics()
    private val trailerAvailability by lazy {
        val history = getSharedPreferences("trailer_history", MODE_PRIVATE)
        TrailerAvailability(
            knownGood = history.getString("working", null)?.split(',').orEmpty(),
            saveGood = { ids -> history.edit().putString("working", ids.joinToString(",")).apply() },
        )
    }
    private val trailersOnly get() = ambient && settings.trailersOnly && settings.autoplayTrailers && !npPlaying
    private var waitingForPreview = false
    private val preparePreview = Runnable {
        if (canAutoplay()) trailerAvailability.preview(titles.getOrNull(index))?.let(trailer::prepare)
    }
    private val prepareNext = Runnable {
        if (resumed && ambient && !musicMode && !npPlaying && settings.autoplayTrailers &&
            (!trailer.isActive || (autoplayTrailer && trailer.playing)) &&
            titles.size > 1 && rotation.deadline != null) {
            trailerAvailability.preview(titles[nextIndex()])?.let(trailer::prepare)
        }
    }
    private val fadePreview = Runnable {
        if (ambient && autoplayTrailer && trailer.playing && rotation.deadline != null && nextIndex() != index) {
            trailerContainer.fadeTo(0f, PREVIEW_FADE_MS).setInterpolator(easeInOut).start()
        }
    }

    // apps state
    private var allApps: List<AppEntry> = emptyList()
    private var drawerBgJob: Job? = null
    private var favourites: MutableList<String> = mutableListOf()
    private var lastRowPosition = 0
    private var accent = GlowView.NEUTRAL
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
    private lateinit var files: LauncherFiles
    private lateinit var updates: LauncherUpdates
    private lateinit var networkStatus: NetworkStatus
    private var hidden = emptySet<String>()
    private var appLoadJob: Job? = null
    private val settingsPanel by lazy {
        SettingsPanel(this, scope, root, { settings }, ::changeSettings, ::settingsAction, updates, { accent })
    }
    private fun motion(ms: Long) = settings.motion.duration(ms)

    // now playing state
    private var npInfo: NowPlayingInfo? = null
    private var npArtKey: String? = null
    private var npArtBitmap: Bitmap? = null
    private var npGlowBitmap: Bitmap? = null
    private var npBlurBitmap: Bitmap? = null
    private var npArtToken = 0
    private var npArtJob: Job? = null
    private var npPlaying = false

    private val fadeUiRunnable = Runnable { fadeUi() }
    private val idleRunnable = Runnable { tryEnterAmbient() }
    private val autoplayRunnable = Runnable { tryAutoplay() }
    private val autoplayTimeout = Runnable { if (autoplayTrailer && !ambient) advancePreview() }
    private val rotateTitle = Runnable {
        if (rotationMode() != ShowcaseRotation.Mode.PAUSED) advancePreview()
    }

    // A trailer that never starts must not stall rotation (autoplay) or leave the screen stuck on STOP (clicked).
    private val autoplayStartTimeout = Runnable { if (trailer.isActive) onTrailerError(-1) }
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
        updates = LauncherUpdates(this, scope)
        scope.launch {
            val notice = findViewById<TextView>(R.id.updateNotice)
            updates.status.collect { status ->
                notice.isVisible = !ambient && status.tag != null
                if (status.tag != null) {
                    val action = if (status.canInstall) "Install in Settings" else "See Settings"
                    notice.text = if (status.progress != null) status.message else "NewGen ${status.tag} · $action"
                }
            }
        }
        hidden = apps.hidden()
        files = LauncherFiles(this, scope, apps,
            snapshot = { LauncherBackup(settings, apps.favourites(), hidden) },
            restore = { data ->
                apps.saveFavourites(data.favourites)
                apps.saveHidden(data.hidden)
                hidden = data.hidden
                favourites = data.favourites.toMutableList()
                changeSettings(data.settings)
                refreshRow()
                reloadApps()
            },
            reload = ::reloadApps,
        )
        networkStatus = NetworkStatus(findViewById(R.id.networkStatus), scope)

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
        updates.schedule(settings.autoUpdates, foreground = true)
        networkStatus.show(settings.network)
        nowPlayingController.start()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        exitAmbient(animate = false)
        playEntrance(returning = hasResumed)
        hasResumed = true
        resetIdle()
        updateRotation()
        scheduleAutoplay()
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(idleRunnable)
        cancelAutoplay()
        cancelPrefetch()
        stopTrailer()
        updateRotation()
        super.onPause()
    }

    override fun onStop() {
        started = false
        updates.schedule(settings.autoUpdates, foreground = false)
        networkStatus.show(false)
        stopTrailer()
        handler.removeCallbacks(autoplayRunnable)
        nowPlayingController.stop()
        updateRotation()
        diagnostics.dismiss()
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
        cancelPrefetch()
        logoCache.evictAll()
        scope.cancel()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Home pressed while we are already home: reset to a calm state.
        diagnostics.dismiss()
        menu?.dismiss()
        settingsPopup?.dismiss()
        if (drawerOpen) closeDrawer()
        if (manualTrailer) stopTrailer()
        exitAmbient(animate = false)
        focusRow()
    }

    @Deprecated("Back is handled manually: home screen ignores it")
    @SuppressLint("MissingSuperCall", "GestureBackNavigation")
    override fun onBackPressed() {
        when {
            drawerOpen -> closeDrawer()
            trailer.isActive -> {
                if (trailer.auto) trailerAvailability.stoppedPreview = trailer.videoId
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
        metadata = findViewById(R.id.metadata)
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
        fullscreenHint = findViewById(R.id.fullscreenHint)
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
        }
    }

    private fun kenBurnsFor(v: View) = ObjectAnimator.ofPropertyValuesHolder(
        v,
        PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, KEN_BURNS_SCALE),
        PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, KEN_BURNS_SCALE),
    ).apply { interpolator = linear }

    private fun setupRow() {
        rowAdapter = AppCardAdapter(
            motion = { settings.motion },
            drawerMode = false,
            onClick = { app, _ ->
                when (app.packageName) {
                    AppEntry.ALL_APPS -> openDrawer()
                    AppEntry.SETTINGS -> showSettings()
                    else -> launch(app.packageName)
                }
            },
            onMenu = { app, pos, v -> if (!app.isSpecial) showMenu(app, pos, v, inRow = true) },
            onFocus = {
                lastRowPosition = it
                followAccent(rowAdapter.items[it])
            },
        )
        row.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        row.adapter = rowAdapter
        row.itemAnimator?.changeDuration = 0
        row.setHasFixedSize(true)
    }

    private fun setupDrawer() {
        drawerAdapter = AppCardAdapter(
            motion = { settings.motion },
            drawerMode = true,
            onClick = { app, _ -> launch(app.packageName) },
            onMenu = { app, pos, v -> showMenu(app, pos, v, inRow = false) },
            onFocus = { followAccent(drawerAdapter.items[it]) },
        )
        grid.layoutManager = GridLayoutManager(this, 6)
        grid.adapter = drawerAdapter
        grid.itemAnimator = null
    }

    /** Buttons and settings take the colour of the last focused app; the All apps and Settings tiles keep it. */
    private fun followAccent(app: AppEntry) {
        if (app.isSpecial) return
        accent = app.accent
        btnOpen.tintFocus(accent)
        btnTrailer.tintFocus(accent)
    }

    private fun setupPills() {
        // A match-parent track would expand the wrap-content button to the full row width.
        btnOpen.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                rotationIndicator.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    width = (right - left - marginStart - marginEnd).coerceAtLeast(0)
                }
            }
        }
        for (button in listOf(btnOpen, btnTrailer)) {
            button.setOnFocusChangeListener { view, focused ->
                val scale = if (focused) 1.055f else 1f
                view.animate().scaleX(scale).scaleY(scale)
                    .translationZ(if (focused) 6 * dp else 0f)
                    .setDuration(motion(160)).setInterpolator(easeOut).start()
            }
        }
        btnOpen.setOnClickListener { openInNuvio() }
        btnTrailer.setOnClickListener {
            when {
                autoplayTrailer -> {
                    // Autoplaying muted: TRAILER turns it into a normal trailer with sound.
                    trailer.unmute()
                    handler.removeCallbacks(autoplayTimeout)
                    updateTrailerButton()
                    scheduleUiFade()
                }
                trailer.isActive -> stopTrailer()
                else -> startTrailer()
            }
        }
    }

    /** Small fade helper that resets ViewPropertyAnimator's sticky delay/interpolator. */
    private fun View.fadeTo(alpha: Float, duration: Long, delay: Long = 0): android.view.ViewPropertyAnimator =
        animate().alpha(alpha).setDuration(motion(duration)).setStartDelay(motion(delay)).setInterpolator(easeOut)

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
            if (!musicMode && browse != 0) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val playTrailer = manualTrailer
                    val destination = trailerAvailability.browse(titles, index, browse, trailersOnly && !playTrailer)
                    if (destination == index) return true
                    step(destination - index)
                    if (playTrailer) {
                        if (availableTrailer() != null) startTrailer()
                        else finishManualTrailer()
                    }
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
    private fun playEntrance(returning: Boolean) {
        row.animate().cancel()
        row.alpha = if (returning) 0.86f else 0f
        row.translationY = (if (returning) 5 else 24) * dp
        val duration = if (returning) 220L else ENTRANCE_MS
        row.animate().alpha(1f).translationY(0f).setDuration(motion(duration))
            .setStartDelay(if (returning) 0L else motion(60)).setInterpolator(easeOut).start()
        if (titles.isNotEmpty()) {
            if (!returning) infoBlock.alpha = 0f
            infoBlock.fadeTo(1f, duration).start()
        }
    }

    private fun resetIdle() {
        handler.removeCallbacks(idleRunnable)
        if (resumed && settings.idleSec > 0 && !ambient) handler.postDelayed(idleRunnable, settings.idleSec * 1000L)
    }

    private fun tryEnterAmbient() {
        if (!resumed || ambient) return
        if (drawerOpen || menu != null || settingsPopup != null || manualTrailer || titles.isEmpty()) {
            resetIdle()
            return
        }
        enterAmbient(showDesc = true) // idle screensaver: same fullscreen hero as Up, titles keep rotating
    }

    private fun enterAmbient(showDesc: Boolean = false, byUser: Boolean = false) {
        ambient = true
        findViewById<View>(R.id.updateNotice).isVisible = false
        ambientDesc = showDesc
        ambientByUser = byUser
        handler.removeCallbacks(idleRunnable)
        handler.removeCallbacks(autoplayTimeout)
        if (!trailer.isActive) {
            if (trailersOnly && trailerAvailability.preview(titles.getOrNull(index)) == null && titles.size > 1) {
                val destination = nextIndex()
                if (destination != index) step(destination - index)
            }
            scheduleAutoplay()
        }
        row.animate().alpha(0f).translationY(24 * dp).setDuration(motion(AMBIENT_MS)).setStartDelay(0).setInterpolator(easeInOut).start()
        descView.fadeTo(if (showDesc) 1f else 0f, AMBIENT_MS).start()
        pills.fadeTo(0f, AMBIENT_MS).start()
        retargetAmbientInfo(AMBIENT_MOVE_MS)
        updateMusicMode()
        restartRotation()
    }

    /** Logo + meta lines slide to the bottom-left margin at 80% scale. */
    private fun retargetAmbientInfo(duration: Long) {
        if (!ambient) return
        val anchor = listOfNotNull(descView.takeIf { ambientDesc }, metadata, titleBox).first { it.isVisible }
        infoBlock.pivotX = 0f
        infoBlock.pivotY = anchor.bottom.toFloat()
        val target = (root.height - 48 * dp) - (infoBlock.top + anchor.bottom)
        infoBlock.animate().translationY(target).scaleX(AMBIENT_SCALE).scaleY(AMBIENT_SCALE)
            .setDuration(motion(duration)).setStartDelay(0).setInterpolator(easeInOut).start()
    }

    private fun exitAmbient(animate: Boolean) {
        if (!ambient) return
        ambient = false
        findViewById<View>(R.id.updateNotice).isVisible = updates.status.value.tag != null
        ambientDesc = false
        ambientByUser = false
        if (autoplayTrailer && trailer.playing) trailerContainer.fadeTo(1f, 180).start()
        trailer.discardPrepared()
        setMusicMode(false, animate)
        val d = if (animate) ENTRANCE_MS else 0L
        row.animate().alpha(1f).translationY(0f).setDuration(motion(d)).setStartDelay(0).setInterpolator(easeOut).start()
        descView.fadeTo(1f, d).start()
        pills.fadeTo(1f, d).start()
        infoBlock.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(motion(d)).setStartDelay(0).setInterpolator(easeOut).start()
        resetIdle()
        restartRotation()
        if (autoplayTrailer) handler.postDelayed(autoplayTimeout, AUTOPLAY_MAX_MS)
        scheduleUiFade() // a clicked trailer drops back to the logo view after a while
    }

    private fun updateMusicMode() {
        setMusicMode(ambient && !ambientByUser && npPlaying && settings.musicView && !trailer.isActive, animate = true)
    }

    private fun setMusicMode(on: Boolean, animate: Boolean) {
        if (on == musicMode) return
        musicMode = on
        updateRotation()
        val d = if (animate) 900L else 0L
        if (on) {
            musicBg.setImageBitmap(npBlurBitmap) // a blur still being made is set by setArt
            musicBg.setColorFilter(Color.argb(98, 9, 12, 22), PorterDuff.Mode.SRC_ATOP)
            musicBg.visibility = View.VISIBLE
            musicBg.fadeTo(1f, d).start()
            musicView.visibility = View.VISIBLE
            musicView.alpha = 0f
            musicView.translationY = 16 * dp
            musicView.animate().alpha(1f).translationY(0f).setDuration(motion(if (animate) 700L else 0L))
                .setStartDelay(motion(if (animate) 250L else 0L)).setInterpolator(easeOut).start()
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
            var delivered = false
            val result = runCatching {
                showcase.fetch(sel) { initial ->
                    withContext(Dispatchers.Main.immediate) {
                        if (initial.isNotEmpty() && sel.catalogKey() == settings.catalogKey()) {
                            setTitles(initial, replace = userChange && cached.isEmpty())
                            delivered = true
                        }
                    }
                }
            }
            result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            val fresh = result.getOrDefault(emptyList())
            if (sel.catalogKey() != settings.catalogKey()) return@launch
            when {
                fresh.isNotEmpty() -> setTitles(fresh, replace = !delivered && userChange && cached.isEmpty())
                delivered -> Unit
                // Nothing for this selection: keep the previous list on screen.
                cached.isEmpty() && userChange -> Toast.makeText(
                    this@MainActivity, if (result.isFailure) "No connection" else "Nothing found", Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun setTitles(list: List<Title>, replace: Boolean = false) {
        if (titles.isEmpty() || replace) {
            val wasEmpty = titles.isEmpty()
            trailerAvailability.resetCycle()
            cancelAutoplay()
            if (trailer.isActive) stopTrailer()
            titles = list
            index = 0
            showTitle(first = wasEmpty)
            restartRotation()
        } else {
            val current = titles.getOrNull(index)
            val at = list.indexOfFirst { it.id == current?.id }
            if (at >= 0 || current == null) {
                titles = list
                index = if (at >= 0) at else index % list.size
            } else {
                // The refresh dropped the title on screen: keep it in place so Open and Trailer still match the hero.
                index = index.coerceAtMost(list.size)
                titles = list.toMutableList().apply { add(index, current) }
            }
            updateTrailerButton()
            if (trailerAvailability.forTitle(current) != availableTrailer()) scheduleAutoplay()
            if (titles.size == 1) restartRotation() else updateRotation()
        }
    }

    private fun step(dir: Int) {
        if (titles.isEmpty()) return
        if (trailer.isActive) stopTrailer(keepPrepared = true)
        index = (index + dir).mod(titles.size)
        showTitle(first = false)
        restartRotation()
    }

    private fun nextIndex() = trailerAvailability.nextIndex(
        titles, index, preferVideo = ambient && settings.autoplayTrailers && !npPlaying, only = trailersOnly,
    )

    private fun rotationMode() = ShowcaseRotation.mode(
        visible = resumed && titles.size > 1 && !drawerOpen && settingsPopup == null && menu == null && !musicMode,
        fullscreen = ambient,
        manual = manualTrailer,
        preview = autoplayTrailer,
        controlsFocused = currentFocus === btnOpen || currentFocus === btnTrailer,
        playbackTime = settings.playbackTime,
        waitingForVideo = waitingForPreview || (autoplayTrailer && !trailer.playing),
    )

    /**
     * Animator durations are multiplied by the system animator scale (0.5 on this Shield). Rotation and Ken Burns
     * are wall-clock timings, so compensate. Returns null when animations are disabled (scale 0).
     */
    private fun wallClock(ms: Long): Long? {
        val scale = android.animation.ValueAnimator.getDurationScale()
        return if (scale > 0f) (ms / scale).toLong() else null
    }

    private fun restartRotation() = updateRotation(restart = true)

    // From an app, the first Up selects Open and the second enters fullscreen.
    private fun updateActionHint() {
        val focused = btnOpen.hasFocus() || btnTrailer.hasFocus()
        val fromRow = autoplayTrailer && currentFocus?.let(::isInRow) == true
        fullscreenHint.isVisible = (focused || fromRow) && !manualTrailer
        if (fullscreenHint.isVisible) {
            fullscreenHint.setText(if (focused) R.string.fullscreen_hint else R.string.fullscreen_twice)
        }
        rotationIndicator.isVisible = !ambient && !focused && !trailer.isActive && titles.size > 1 && wallClock(1000L) != null
    }

    private fun updateRotation(restart: Boolean = false) {
        if (!::rotationAnim.isInitialized) return
        updateActionHint()
        val mode = rotationMode()
        val now = SystemClock.uptimeMillis()
        val interval = settings.intervalSec * 1000L
        val previous = rotation.deadline
        rotation.update(now, interval, mode, restart)
        if (!restart && previous == rotation.deadline) return
        handler.removeCallbacks(rotateTitle)
        handler.removeCallbacks(prepareNext)
        handler.removeCallbacks(fadePreview)
        rotationAnim.cancel()
        if (restart) rotationFill.scaleX = 0f
        val deadline = rotation.deadline ?: return
        handler.postAtTime(rotateTitle, deadline)
        // Only draw progress when visible. Fullscreen and disabled animations use the same deadline.
        if (mode == ShowcaseRotation.Mode.FULLSCREEN) {
            handler.postAtTime(prepareNext, maxOf(now, deadline - 4_000L))
            handler.postAtTime(fadePreview, maxOf(now, deadline - motion(PREVIEW_FADE_MS)))
            return
        }
        val remaining = (deadline - now).coerceIn(0L, interval)
        val duration = wallClock(remaining) ?: return
        rotationAnim.setFloatValues(1f - remaining.toFloat() / interval, 1f)
        rotationAnim.duration = duration
        rotationAnim.start()
    }

    private fun showTitle(first: Boolean) {
        val t = titles.getOrNull(index) ?: return
        trailerAvailability.shown(t)
        // Don't leave the previous title's action clickable during the artwork transition.
        updateTrailerButton()
        loadBackdrop(t.background)
        scheduleAutoplay()
        val parts = listOf(titleBox, metadata, descView)
        if (first) {
            bindInfo(t)
            infoBlock.fadeTo(1f, 400).start()
        } else {
            // Out: fade + drift 8dp down. In: staggered fade from 8dp above.
            parts.forEach { v ->
                v.animate().cancel()
                v.animate().alpha(0f).translationY(8 * dp).setDuration(motion(OUT_MS)).setStartDelay(0)
                    .setInterpolator(easeInOut).start()
            }
            handler.postDelayed({
                if (titles.getOrNull(index)?.id != t.id) return@postDelayed // a refresh swaps in new objects
                bindInfo(t)
                parts.forEachIndexed { i, v ->
                    v.translationY = -8 * dp
                    val target = if (ambient && !ambientDesc && (v === descView)) 0f else 1f
                    v.animate().alpha(target).translationY(0f).setDuration(motion(IN_MS)).setStartDelay(motion(i * STAGGER_MS))
                        .setInterpolator(easeOut).start()
                }
                if (ambient) infoBlock.post { retargetAmbientInfo(400) }
            }, motion(OUT_MS) + 10)
        }
        cancelPrefetch()
        if (titles.size > 1 && resumed) handler.postDelayed(prefetchArtwork, 650)
    }

    private val prefetchArtwork = Runnable {
        if (!resumed || titles.size < 2 || musicMode) return@Runnable
        val next = nextIndex()
        if (next == index) return@Runnable
        val title = titles[next]
        nextBackdrop = imageLoader.enqueue(artRequest(title.background).build())
        title.logo?.takeIf { logoCache.get(it) == null }?.let {
            nextLogo = imageLoader.enqueue(artRequest(it, logo = true).build())
        }
    }

    private fun cancelPrefetch() {
        handler.removeCallbacks(prefetchArtwork)
        nextBackdrop?.dispose()
        nextLogo?.dispose()
        nextBackdrop = null
        nextLogo = null
    }

    // Display and prefetch share decode sizes and memory keys. Avoid full poster-size logo decodes.
    private fun artRequest(url: String, logo: Boolean = false): ImageRequest.Builder {
        val display = resources.displayMetrics
        val width = if (logo) (340 * dp).toInt() else display.widthPixels
        val height = if (logo) (110 * dp).toInt() else display.heightPixels
        return ImageRequest.Builder(this).data(url).allowHardware(false)
            .size(width, height)
            .scale(if (logo) coil.size.Scale.FIT else coil.size.Scale.FILL)
            .memoryCacheKey("$url@$width:$height")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            cancelPrefetch()
            logoCache.evictAll()
            if (::trailer.isInitialized) trailer.discardPrepared()
        }
    }

    /** Nuvio-style hero: logo (text fallback), "genres  •  year", "RUNTIME  •  [IMDb] 7.8", description. */
    private fun bindInfo(t: Title) {
        val token = ++logoToken
        logoJob?.cancel()
        logoRequest?.dispose()
        val cachedLogo = t.logo?.let { logoCache.get(it) }
        titleView.text = t.name
        logo.setImageDrawable(null)
        val showText = {
            logo.visibility = View.INVISIBLE
            titleView.visibility = View.VISIBLE
        }
        if (t.logo == null) {
            showText()
        } else if (cachedLogo != null) {
            showLogo(BitmapDrawable(resources, cachedLogo.bitmap), cachedLogo.pad)
        } else {
            titleView.visibility = View.INVISIBLE
            logo.visibility = View.INVISIBLE
            logoRequest = imageLoader.enqueue(
                artRequest(t.logo, logo = true)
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
                                else {
                                    logoCache.put(t.logo, processed)
                                    showLogo(BitmapDrawable(resources, processed.bitmap), processed.pad)
                                }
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
        metadata.isVisible = genreLine.isVisible || ratingLine.isVisible
        genreLine.setPaddingRelative(0, 0, if (ratingLine.isVisible) (12 * dp).toInt() else 0, 0)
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

    private fun availableTrailer() = trailerAvailability.forTitle(titles.getOrNull(index))

    private fun updateTrailerButton() {
        val video = availableTrailer()
        val action = settings.trailerAction(
            hasTrailer = video != null,
            manual = manualTrailer,
            preview = autoplayTrailer,
            blocked = npPlaying || video == trailerAvailability.stoppedPreview,
        )
        val show = action != ShowcaseSettings.TrailerAction.HIDDEN
        if (!show && btnTrailer.isFocused) btnOpen.requestFocus()
        btnTrailer.isVisible = show
        if (show && btnTrailer.tag != action) {
            val (label, icon) = when (action) {
                ShowcaseSettings.TrailerAction.STOP -> R.string.stop to R.drawable.ic_preview_stop
                ShowcaseSettings.TrailerAction.UNMUTE -> R.string.unmute to R.drawable.ic_preview_sound
                else -> R.string.trailer to R.drawable.ic_preview_play
            }
            btnTrailer.setText(label)
            btnTrailer.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
            btnTrailer.tag = action
        }
        updateActionHint()
    }

    private fun loadBackdrop(url: String) {
        val token = ++backdropToken
        val req = artRequest(url)
            .target(onSuccess = { d -> if (token == backdropToken) crossfadeBackdrop(d) })
            .build()
        backdropRequest?.dispose() // holding Left/Right must not queue a download per title passed
        backdropRequest = imageLoader.enqueue(req)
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
        back.animate().alpha(1f).setDuration(motion(BACKDROP_FADE_MS)).setStartDelay(0).setInterpolator(easeInOut)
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
        if (!resumed) return
        val id = availableTrailer() ?: return
        playTrailer(id, auto = false)
    }

    private fun cancelAutoplay(keepPrepared: Boolean = false) {
        handler.removeCallbacks(autoplayRunnable)
        handler.removeCallbacks(preparePreview)
        waitingForPreview = false
        if (!keepPrepared) trailer.discardPrepared()
    }

    private fun scheduleAutoplay(immediate: Boolean = false) {
        val eligible = canAutoplay() && trailerAvailability.preview(titles.getOrNull(index)) != null
        cancelAutoplay(keepPrepared = eligible)
        waitingForPreview = eligible && ambient
        updateRotation()
        if (!eligible) return
        if (!ambient && !immediate) handler.postDelayed(preparePreview, 700)
        // Let held D-pad presses settle without building a WebView for every title passed.
        handler.postDelayed(autoplayRunnable, when {
            immediate -> 0L
            ambient -> FULLSCREEN_DELAY_MS
            else -> AUTOPLAY_DELAY_MS
        })
    }

    private fun canAutoplay() = resumed && settings.autoplayTrailers && !trailer.isActive &&
        !npPlaying && !drawerOpen && menu == null && settingsPopup == null

    private fun tryAutoplay() {
        waitingForPreview = false
        val id = trailerAvailability.preview(titles.getOrNull(index))
        // Don't load another iframe at the very end of the current title's slot.
        if (!canAutoplay() || id == null ||
            (ambient && rotation.deadline?.let { it - SystemClock.uptimeMillis() < 3_000L } == true)) {
            trailer.discardPrepared()
            updateRotation()
            return
        }
        playTrailer(id, auto = true)
    }

    private fun playTrailer(id: String, auto: Boolean) {
        cancelAutoplay(keepPrepared = true)
        handler.removeCallbacks(autoplayTimeout)
        handler.removeCallbacks(autoplayStartTimeout)
        handler.removeCallbacks(fadeUiRunnable)
        trailer.play(id, muted = auto && !settings.autoplaySound, auto = auto)
        if (auto && !ambient) handler.postDelayed(autoplayTimeout, AUTOPLAY_MAX_MS)
        val timeout = if (auto && ambient) FULLSCREEN_START_TIMEOUT_MS else AUTOPLAY_START_TIMEOUT_MS
        handler.postDelayed(autoplayStartTimeout, timeout)
        updateTrailerButton()
        updateRotation()
        updateGlow()
    }

    private fun stopTrailer(keepPrepared: Boolean = false) {
        if (!trailer.isActive) return
        trailer.stop(keepPrepared)
        updateTrailerButton()
        handler.removeCallbacks(fadeUiRunnable)
        handler.removeCallbacks(autoplayTimeout)
        handler.removeCallbacks(autoplayStartTimeout)
        showUi()
        updateRotation()
        updateGlow()
    }

    override fun onTrailerPlaying(startupMs: Long) {
        diagnostics.started(startupMs)
        trailer.videoId?.let(trailerAvailability::played)
        handler.removeCallbacks(autoplayStartTimeout)
        trailerContainer.fadeTo(1f, 420).setInterpolator(easeInOut).start()
        updateRotation()
        if (!trailer.auto) scheduleUiFade()
    }

    override fun onBufferingChanged(buffering: Boolean, elapsedMs: Long) {
        if (buffering) trailer.discardPrepared() else diagnostics.buffered(elapsedMs)
        updateRotation()
    }

    private fun advancePreview(ended: Boolean = false) {
        val next = nextIndex()
        if (next != index) step(next - index) else {
            // Allow the only working trailer to finish, then recheck for recovered previews.
            if (ended || !trailersOnly) stopTrailer()
            else if (!trailer.isActive && trailersOnly) scheduleAutoplay()
            restartRotation()
        }
    }

    override fun onTrailerEnded() {
        if (trailer.auto) advancePreview(ended = true) else finishManualTrailer()
    }

    override fun onTrailerStalled() {
        diagnostics.stalled()
        if (autoplayTrailer) {
            trailer.videoId?.let { trailerAvailability.failed(it, -3) }
            advancePreview(ended = true)
        } else if (manualTrailer) {
            trailerAvailability.stoppedPreview = trailer.videoId
            finishManualTrailer()
            toast("Trailer interrupted. Try again.")
        }
    }

    private fun finishManualTrailer() {
        stopTrailer()
        if (ambient && !ambientByUser) exitAmbient(animate = true)
        resetIdle()
    }

    override fun onTrailerError(code: Int) {
        val id = trailer.videoId ?: return
        diagnostics.failed(code)
        trailerAvailability.failed(id, code)
        val preview = trailer.auto
        stopTrailer()
        // A rejected embed can have another trailer in the same catalogue entry.
        if (availableTrailer() != null) {
            if (preview) scheduleAutoplay(immediate = true) else startTrailer()
        } else if (preview && canSkipFailedPreview()) {
            advancePreview()
        } else if (!preview) {
            finishManualTrailer()
            Toast.makeText(this, "Trailer unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    // Keep the title stable while the user is deciding whether to open it.
    private fun canSkipFailedPreview() = canAutoplay() &&
        (ambient || (!btnOpen.hasFocus() && !btnTrailer.hasFocus()))

    override fun onPreparationError(id: String, code: Int) {
        val current = !trailer.isActive && availableTrailer() == id
        diagnostics.failed(code)
        trailerAvailability.failed(id, code)
        if (current) {
            updateTrailerButton()
            if (availableTrailer() == null && canSkipFailedPreview()) advancePreview()
        } else if (ambient && (rotation.deadline ?: 0L) - SystemClock.uptimeMillis() > 1_800L) {
            handler.removeCallbacks(prepareNext)
            handler.post(prepareNext)
        }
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
        appLoadJob?.cancel()
        appLoadJob = scope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { apps.loadApps() }.onFailure { Log.w(TAG, "App scan failed", it) }.getOrNull()
            }
            // Package scans are snapshots, not evidence that an app was uninstalled.
            // Only explicit edits or a restore can change the saved list.
            if (!list.isNullOrEmpty()) allApps = list
            if (!initialFocusDone) favourites = withContext(Dispatchers.IO) { apps.favourites() }
            refreshRow()
            if (drawerOpen) refreshDrawer()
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

    private fun refreshDrawer() {
        drawerAdapter.submit(allApps.filterNot { it.packageName in hidden })
        val count = drawerAdapter.itemCount
        findViewById<TextView>(R.id.drawerCount).text = resources.getQuantityString(R.plurals.drawer_count, count, count)
        if (drawerAdapter.itemCount == 0) {
            closeDrawer()
            toast("No visible apps · Manage hidden apps in Settings")
        }
    }

    private fun setHidden(packages: Set<String>) {
        hidden = packages.toSet()
        apps.saveHidden(hidden)
        if (drawerOpen) refreshDrawer()
    }

    private fun openDrawer() {
        if (drawerOpen) return
        drawerOpen = true
        menu?.dismiss()
        cancelAutoplay()
        if (autoplayTrailer) stopTrailer()
        updateRotation()
        drawerBgJob?.cancel()
        val src = (currentBackdrop as? BitmapDrawable)?.bitmap
        if (src == null) {
            drawerBg.setImageBitmap(null)
        } else {
            // Scaled off the UI thread; the drawer is still fading in when it lands.
            drawerBgJob = scope.launch {
                val bg = withContext(Dispatchers.Default) { blurredBackdrop(src) }
                if (drawerOpen) drawerBg.setImageBitmap(bg)
            }
        }
        refreshDrawer()
        if (!drawerOpen) return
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
        if (!trailer.isActive) scheduleAutoplay()
        drawerBgJob?.cancel()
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

    private fun blurredBackdrop(src: Bitmap): Bitmap? {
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
                tintFocus(app.accent)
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
            if (pos < rowAdapter.itemCount - 3) item(R.string.move_right) { moveFavourite(pos, pos + 1) }
        }
        if (pkg in hidden) item(R.string.show_app) { setHidden(hidden - pkg) }
        else item(R.string.hide_app) { setHidden(hidden + pkg) }
        item(R.string.choose_banner) { files.choose(pkg, asIcon = false) }
        item(R.string.choose_icon) { files.choose(pkg, asIcon = true) }
        if (apps.hasArtwork(pkg)) item(R.string.reset_art) { files.reset(pkg) }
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
        popup.setOnDismissListener {
            if (menu === popup) menu = null
            resetIdle()
            updateRotation()
            scheduleAutoplay()
        }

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
        y = y.coerceIn(margin, maxOf(margin, root.height - h - margin))
        menu = popup
        cancelAutoplay()
        if (autoplayTrailer) stopTrailer()
        updateRotation()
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
        val visible = rowAdapter.items.filterNot { it.isSpecial }.map { it.packageName }
        favourites = reorderedFavourites(favourites, visible, from, to)?.toMutableList() ?: return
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

    /** Settings overlay (see [SettingsPanel]); MainActivity only tracks it and restores its own state on dismiss. */
    private fun showSettings() {
        menu?.dismiss()
        settingsPopup?.dismiss()
        settingsPanel.show(
            onShow = { popup ->
                settingsPopup = popup
                cancelAutoplay()
                updateRotation()
                if (autoplayTrailer) stopTrailer()
                // Keep the centred panel clear of the description underneath.
                infoBlock.fadeTo(0.12f, 200).start()
            },
            onDismiss = { popup ->
                if (settingsPopup === popup) settingsPopup = null
                if (started && !trailer.isActive) scheduleAutoplay()
                if (!musicMode) infoBlock.fadeTo(1f, 250).start()
                resetIdle()
                updateRotation()
            },
        )
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun settingsAction(action: SettingsPanel.Action) {
        if (action != SettingsPanel.Action.DIAGNOSTICS) settingsPopup?.dismiss()
        when (action) {
            SettingsPanel.Action.DIAGNOSTICS -> diagnostics.show(this, root, updates.installed, accent) { resetIdle() }
            SettingsPanel.Action.HIDDEN -> {
                if (hidden.isEmpty()) {
                    toast("No hidden apps · Hold OK on an app to hide it")
                    return
                }
                val packages = hidden.sorted()
                val labels = allApps.associate { it.packageName to it.label }
                val names = packages.map { labels[it] ?: it }.toTypedArray()
                val selected = mutableSetOf<String>()
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Select apps to show again")
                    .setMultiChoiceItems(names, BooleanArray(names.size)) { _, i, checked ->
                        if (checked) selected.add(packages[i]) else selected.remove(packages[i])
                    }
                    .setPositiveButton("Show selected") { _, _ -> setHidden(hidden - selected) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            SettingsPanel.Action.EXPORT -> files.save()
            SettingsPanel.Action.IMPORT -> files.load()
            SettingsPanel.Action.RELEASES -> {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ReleaseCheck.PAGE)))
                } catch (e: ActivityNotFoundException) {
                    toast("Open ${ReleaseCheck.PAGE} in a browser")
                }
            }
        }
    }

    private fun changeSettings(new: ShowcaseSettings) {
        val s = new.sanitized()
        val old = settings
        settings = s
        s.save(this)
        if (s.idleSec != old.idleSec) resetIdle()
        if (s.network != old.network) networkStatus.show(started && s.network)
        if (s.autoUpdates != old.autoUpdates) updates.schedule(s.autoUpdates, started)
        if (s.catalogKey() != old.catalogKey()) {
            loadJob?.cancel()
            // Debounce so cycling through genres doesn't fire a request per step.
            handler.removeCallbacks(applySettingsRunnable)
            handler.postDelayed(applySettingsRunnable, 600)
        }
        if (s.intervalSec != old.intervalSec) restartRotation()
        if (s.autoplayTrailers != old.autoplayTrailers || s.autoplaySound != old.autoplaySound) {
            if (autoplayTrailer) stopTrailer()
            if (s.autoplayTrailers) { trailerAvailability.stoppedPreview = null; scheduleAutoplay() }
            updateTrailerButton()
        }
        if (s.musicView != old.musicView) updateMusicMode()
    }

    // endregion

    // region now playing

    private fun renderNowPlaying(info: NowPlayingInfo?) {
        npInfo = info
        if (info == null) {
            val musicEnded = npPlaying
            npPlaying = false
            if (musicEnded) {
                updateTrailerButton()
                if (started && !trailer.isActive) scheduleAutoplay()
            }
            npArtKey = null
            if (npArtBitmap != null || npArt.drawable != null) setArt(null)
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
        mvArtist.isVisible = info.artist.isNotBlank()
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
        if (npPlaying && !wasPlaying) {
            cancelAutoplay()
            if (autoplayTrailer) stopTrailer()
            updateRotation()
        }
        if (npPlaying != wasPlaying) {
            updateTrailerButton()
            if (!npPlaying) scheduleAutoplay()
        }

        val key = "${info.title}|${info.artist}|${info.artUri}|${info.artBitmap?.let(::artFingerprint)}"
        if (key != npArtKey) {
            npArtKey = key
            // A different track must not inherit stale art while its URI loads.
            if (info.artBitmap == null) setArt(null)
            when {
                info.artBitmap != null -> setArt(info.artBitmap)
                info.artUri != null -> imageLoader.enqueue(
                    ImageRequest.Builder(this).data(info.artUri).allowHardware(false)
                        .target(
                            onSuccess = { d -> if (npArtKey == key) setArt((d as? BitmapDrawable)?.bitmap, d) },
                            onError = { if (npArtKey == key) setArt(null) },
                        ).build()
                )
                else -> Unit
            }
        }
        updateMusicMode()
        updateNowPlayingWidget()
        updateGlow()
    }

    /** The small top-right widget: visible while something plays, hidden while the music view is shown. */
    private fun updateNowPlayingWidget() {
        val show = npInfo != null && !musicMode
        if (show) {
            if (!nowPlaying.isVisible) {
                nowPlaying.visibility = View.VISIBLE
                nowPlaying.alpha = 0f
            }
            // Also reverses a fade-out that was still running (pause then play within a moment).
            if (nowPlaying.alpha < 1f) nowPlaying.fadeTo(1f, 250).start()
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
        val token = ++npArtToken
        npArtJob?.cancel()
        npBlurBitmap = null
        // Keep the old colour wash until the next track's blur is ready.
        if (!musicMode || bitmap == null) musicBg.setImageDrawable(null)
        if (bitmap == null) {
            npGlowBitmap = null
            glow.setImageBitmap(null)
            updateGlow()
            return
        }
        // Glow and music-view blur are made off the UI thread; a result for older art is dropped.
        npArtJob = scope.launch {
            val (glowBmp, blurBmp) = withContext(Dispatchers.Default) {
                runCatching { Visuals.cornerGlow(bitmap) }.getOrNull() to runCatching { Visuals.blur(bitmap) }.getOrNull()
            }
            if (token != npArtToken) return@launch
            npGlowBitmap = glowBmp
            npBlurBitmap = blurBmp
            glow.setImageBitmap(glowBmp)
            if (musicMode) {
                val previous = (musicBg.drawable as? BitmapDrawable)?.bitmap
                if (previous != null && blurBmp != null && motion(450) > 0 && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    val transition = android.graphics.drawable.TransitionDrawable(arrayOf(
                        BitmapDrawable(resources, previous), BitmapDrawable(resources, blurBmp)
                    ))
                    musicBg.setImageDrawable(transition)
                    transition.startTransition(motion(450).toInt())
                    musicBg.postDelayed({
                        if (musicBg.drawable === transition) musicBg.setImageBitmap(blurBmp)
                    }, motion(450) + 32)
                } else musicBg.setImageBitmap(blurBmp)
            }
            updateGlow()
        }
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
        private const val AMBIENT_MS = 600L
        private const val AMBIENT_MOVE_MS = 900L
        private const val AMBIENT_SCALE = 0.8f
        private const val AUTOPLAY_DELAY_MS = 4_000L
        private const val PREVIEW_FADE_MS = 380L
        private const val FULLSCREEN_DELAY_MS = 400L
        private const val FULLSCREEN_START_TIMEOUT_MS = 8_000L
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
