package dev.caraalink.video

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import dev.caraalink.diagnostics.DiagnosticLogger
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager

/**
 * Owns what the car sees. One private virtual display (never seen by DeX)
 * renders into the encoder's surface and shows Android Auto or a status screen.
 * All work happens on the main thread.
 */
class CarDisplay(
    private val context: Context,
    private val onOpenAa: () -> Unit,
    /** A launcher tile asked for YouTube or Radio; CarSession closes Android Auto, then calls [openApp]. */
    private val onOpenApp: (Mode) -> Unit,
) {
    enum class Mode { STATUS, AA, MIRROR, YOUTUBE, RADIO, NETFLIX }

    /** One of the phone-run car apps is on screen (YouTube, Radio, Netflix). */
    val inApp get() = mode == Mode.YOUTUBE || mode == Mode.RADIO || mode == Mode.NETFLIX

    /** A video app: its screen isn't rebuilt for a theme or language change (that would stop the video). */
    private val inVideo get() = mode == Mode.YOUTUBE || mode == Mode.NETFLIX

    private val main = Handler(Looper.getMainLooper())
    private val logger = DiagnosticLogger(context, "car-display")
    private var carDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    @Volatile var mode = Mode.STATUS
        private set
    /** Last status screen shown; stays put while Android Auto is on screen. */
    @Volatile var screen = CarScreen.STARTING
        private set
    private var touchDownAt = 0L

    // The encoder surface last handed over, so mirroring can take it and give it back.
    private var surface: Surface? = null
    private var surfaceW = 0
    private var surfaceH = 0
    private var surfaceDpi = 0
    @Volatile private var mirror: PhoneMirror? = null
    private val gesture = GestureRecorder()
    private var gestureOnPhone = false

    /**
     * Day/night: checked every minute (and right away when Settings changes it); a change rebuilds the screen
     * in the new look. Not while YouTube is open, where rebuilding would reload the video: it follows on the
     * next screen.
     */
    private val themeTick = object : Runnable {
        override fun run() {
            refreshTheme()
            main.postDelayed(this, 60_000)
        }
    }
    private val themePrefs = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "car_theme") main.post { refreshTheme() }
        // A new language: build the car screen again in it (YouTube keeps playing; it follows next time).
        if (key == dev.caraalink.settings.Lang.PREF) main.post {
            if (carDisplay != null && !inVideo && mode != Mode.AA && mirror == null) showCurrent()
        }
    }
    private var themeWatching = false

    /** The odd-even popup has been shown on this connection (one CarDisplay per connection). */
    private var oddEvenShown = false

    /** What was said to the voice button on the car Home, for the YouTube screen about to open. */
    private var youTubeQuery: String? = null

    private fun refreshTheme() {
        if (carDisplay == null || inVideo || mode == Mode.AA || mirror != null) return
        if (CarTheme.isDark(context) != CarUi.dark) {
            logger.log("car look: ${if (CarTheme.isDark(context)) "night (dark)" else "day (light)"}")
            showCurrent()
        }
    }

    private fun watchTheme() {
        if (themeWatching) return
        themeWatching = true
        main.postDelayed(themeTick, 60_000)
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).registerOnSharedPreferenceChangeListener(themePrefs)
    }

    /** Point the car display at a (new) encoder surface of [w]x[h]. */
    fun attach(surface: Surface, w: Int, h: Int) = main.post {
        val dpi = (minOf(w, h) / 720f * 213).toInt().coerceIn(120, 320)
        this.surface = surface
        surfaceW = w
        surfaceH = h
        surfaceDpi = dpi
        val m = mirror
        // While mirroring, the phone screen owns the encoder; our own display waits without a surface.
        val own = if (m != null) null else surface
        val existing = carDisplay
        if (existing == null) {
            val dm = context.getSystemService(DisplayManager::class.java)
            carDisplay = dm.createVirtualDisplay("CarAALink", w, h, dpi, own, 0)
            if (carDisplay == null) logger.log("createVirtualDisplay returned null -- the car gets no picture")
        } else {
            existing.resize(w, h, dpi)
            existing.surface = own
        }
        watchTheme()
        if (m != null) m.attach(surface, w, h, dpi) else showCurrent()
    }

    /**
     * Shows the phone's own screen on the car (for apps Android Auto won't run, like YouTube) until
     * [stopMirror], the owner stops it from the status bar, or the session ends.
     */
    fun startMirror(projection: MediaProjection) = main.post {
        mirror?.end()
        val m = PhoneMirror(context, projection) { onMirrorEnded() }
        mirror = m
        mode = Mode.MIRROR
        presentation?.dismiss()
        presentation = null
        carDisplay?.surface = null
        surface?.let { m.attach(it, surfaceW, surfaceH, surfaceDpi) }
        if (mirror === m) {
            PhoneMirror.markActive()
            logger.log("mirroring the phone screen at ${surfaceW}x$surfaceH")
        }
    }

    fun stopMirror() = main.post { mirror?.end() }

    private fun onMirrorEnded() {
        mirror = null
        gestureOnPhone = false
        logger.log("mirroring ended")
        carDisplay?.surface = surface
        screen = CarScreen.CLOSED
        mode = Mode.STATUS
        showCurrent()
    }

    fun showStatus(screen: CarScreen) = main.post {
        // YouTube or Radio on the car: Android Auto's comings and goings in the background don't
        // interrupt them, and the screen stays "closed" so nothing reopens Android Auto on its own.
        if (inApp) return@post
        this.screen = screen
        // Android Auto's own comings and goings don't interrupt a mirrored phone screen.
        if (mirror != null) return@post
        mode = Mode.STATUS
        showCurrent()
    }

    /**
     * Shows a live Android Auto session at [videoWidth]x[videoHeight] (the
     * resolution actually negotiated with the phone -- see
     * AaServiceDiscovery.configFromSettings()). [onSurface]/[onTouch] wire
     * the decoder and touch forwarding; the caller (CarSession) owns the
     * actual AaSessionProbe/AaVideoDecoder/AaAudioPlayer.
     */
    fun showAa(
        videoWidth: Int,
        videoHeight: Int,
        widthMargin: Int = 0,
        heightMargin: Int = 0,
        onSurface: (Surface?) -> Unit,
        onTouch: (pointers: List<Triple<Int, Int, Int>>, actionIndex: Int, action: Int) -> Unit,
    ) = main.post {
        aaVideoSize = videoWidth to videoHeight
        aaMargin = widthMargin to heightMargin
        aaOnSurface = onSurface
        aaOnTouch = onTouch
        // Opening Android Auto takes the car screen back from mirroring.
        mirror?.end()
        mode = Mode.AA
        showCurrent()
    }

    private var aaVideoSize: Pair<Int, Int>? = null
    private var aaMargin: Pair<Int, Int> = 0 to 0
    private var aaOnSurface: ((Surface?) -> Unit)? = null
    private var aaOnTouch: ((pointers: List<Triple<Int, Int, Int>>, actionIndex: Int, action: Int) -> Unit)? = null

    /**
     * YouTube or Radio on the car screen, both run by AA Bridge on the phone with no Android Auto.
     * The caller (CarSession) closes Android Auto first.
     */
    fun openApp(app: Mode) = main.post {
        if (app != Mode.YOUTUBE && app != Mode.RADIO && app != Mode.NETFLIX) return@post
        mirror?.end()
        screen = CarScreen.CLOSED
        mode = app
        showCurrent()
    }

    /** Back to the car's home (launcher). The radio keeps playing; YouTube stops with its screen. */
    fun closeApp() = main.post {
        if (!inApp) return@post
        mode = Mode.STATUS
        screen = CarScreen.CLOSED
        showCurrent()
    }

    /** The rail's Android Auto icon inside YouTube or Radio: leave the app, then open Android Auto. */
    private fun leaveAppFor(open: () -> Unit) {
        mode = Mode.STATUS
        screen = CarScreen.CLOSED
        open()
    }

    /** Car Back inside an app: a step back in YouTube, otherwise home. */
    fun appBack() = main.post {
        if (!inApp) return@post
        val handled = (presentation as? CarBackHandler)?.back() ?: false
        if (!handled) {
            mode = Mode.STATUS
            screen = CarScreen.CLOSED
            showCurrent()
        }
    }

    private fun showCurrent() {
        val display = carDisplay?.display ?: return
        CarTheme.apply(context)
        presentation?.dismiss()
        presentation = try {
            when {
                mode == Mode.AA && aaVideoSize != null -> aaPresentation(display)
                // YouTube's website (default; sign-in, dark) or the built-in player, per Settings.
                mode == Mode.YOUTUBE && dev.caraalink.settings.AppSettings.youtubeBuiltInPlayer(context) -> CarYouTubePresentation(
                    context, display, onHome = { closeApp() },
                    onOpenAa = { leaveAppFor(onOpenAa) }, onOpenRadio = { onOpenApp(Mode.RADIO) },
                    initialQuery = youTubeQuery.also { youTubeQuery = null },
                )
                mode == Mode.YOUTUBE -> CarYouTubeWebPresentation(
                    context, display, onHome = { closeApp() },
                    onOpenAa = { leaveAppFor(onOpenAa) }, onOpenRadio = { onOpenApp(Mode.RADIO) },
                    initialQuery = youTubeQuery.also { youTubeQuery = null },
                )
                mode == Mode.NETFLIX -> CarNetflixPresentation(context, display, onHome = { closeApp() })
                mode == Mode.RADIO -> CarRadioPresentation(
                    context, display, onHome = { closeApp() },
                    onOpenAa = { leaveAppFor(onOpenAa) }, onOpenYouTube = { onOpenApp(Mode.YOUTUBE) },
                )
                // YouTube was playing when the head unit dropped the link (a phone call): straight back to it.
                screen == CarScreen.CLOSED && CarYouTubeResume.pending() -> {
                    mode = Mode.YOUTUBE
                    CarYouTubeWebPresentation(
                        context, display, onHome = { closeApp() },
                        onOpenAa = { leaveAppFor(onOpenAa) }, onOpenRadio = { onOpenApp(Mode.RADIO) },
                    )
                }
                // Home on the car (Android Auto closed): the Android Auto-style launcher.
                screen == CarScreen.CLOSED -> {
                    mode = Mode.STATUS
                    CarHomePresentation(
                        context, display, onOpenAa = onOpenAa,
                        onOpenYouTube = { onOpenApp(Mode.YOUTUBE) },
                        onOpenRadio = { onOpenApp(Mode.RADIO) },
                        onOpenNetflix = { onOpenApp(Mode.NETFLIX) },
                        onSearchYouTube = { query ->
                            youTubeQuery = query
                            onOpenApp(Mode.YOUTUBE)
                        },
                        // Today's odd-even plate day, the first time the car Home shows on this connection.
                        showOddEvenPopup = !oddEvenShown,
                        onOddEvenOk = { oddEvenShown = true },
                    )
                }
                else -> {
                    mode = Mode.STATUS
                    CarStatusPresentation(
                        context, display, screen, onOpenAa,
                        onOpenYouTube = { onOpenApp(Mode.YOUTUBE) },
                        onOpenRadio = { onOpenApp(Mode.RADIO) },
                    )
                }
            }.also { it.show() }
        } catch (e: WindowManager.InvalidDisplayException) {
            logger.log("presentation failed: $e")
            null
        }
    }

    private fun aaPresentation(display: Display): Presentation {
        val (w, h) = aaVideoSize!!
        val (wm, hm) = aaMargin
        return AaCarPresentation(
            context, display, w, h, wm, hm,
            onSurface = { s -> aaOnSurface?.invoke(s) },
            onTouch = { pointers, actionIndex, action -> aaOnTouch?.invoke(pointers, actionIndex, action) },
        )
    }

    /** Car touch in car-display pixels, delivered to whatever is on screen. */
    fun touch(action: Int, x: Float, y: Float) = main.post {
        mirror?.let { m ->
            mirrorTouch(m, action, x, y)
            return@post
        }
        val view = presentation?.window?.decorView ?: return@post
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchDownAt = now
        val ev = MotionEvent.obtain(touchDownAt, now, action, x, y, 0)
        view.dispatchTouchEvent(ev)
        ev.recycle()
    }

    /** Car touches replayed on the phone as accessibility gestures (see MirrorTouchService). */
    private fun mirrorTouch(m: PhoneMirror, action: Int, x: Float, y: Float) {
        val (pw, ph) = m.phoneSize()
        val now = SystemClock.uptimeMillis()
        // Without touch control the car can't steer the phone, so two quick taps take the car back to Home.
        if (action == MotionEvent.ACTION_UP && !MirrorTouchService.isEnabled(context)) {
            if (now - lastTapAt < DOUBLE_TAP_MS) {
                lastTapAt = 0L
                logger.log("double tap on the car -- leaving the phone screen")
                m.end()
                return
            }
            lastTapAt = now
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val p = MirrorGeometry.toPhone(x, y, pw, ph, surfaceW, surfaceH)
                gestureOnPhone = p != null
                if (p != null) gesture.down(p.first, p.second, now)
            }
            MotionEvent.ACTION_MOVE -> if (gestureOnPhone) {
                val p = MirrorGeometry.toPhoneClamped(x, y, pw, ph, surfaceW, surfaceH)
                gesture.move(p.first, p.second)
            }
            MotionEvent.ACTION_UP -> if (gestureOnPhone) {
                gestureOnPhone = false
                val p = MirrorGeometry.toPhoneClamped(x, y, pw, ph, surfaceW, surfaceH)
                val stroke = gesture.up(p.first, p.second, now) ?: return
                if (!MirrorTouchService.dispatch(stroke)) logger.log("car touch not passed on: touch control is off in Accessibility settings")
            }
        }
    }

    private var lastTapAt = 0L

    /** Car Back while mirroring: the phone's own Back. */
    fun mirrorBack(): Boolean = mirror != null && MirrorTouchService.back()

    /** Draws the current screen again, so a still picture still gives the encoder a fresh frame. */
    fun redraw() = main.post { presentation?.window?.decorView?.invalidate() }

    /**
     * The head unit went away (switched off, Bluetooth gone): leave YouTube or Radio for the car Home, so
     * nothing keeps playing on the phone for a car that is no longer there. The radio itself is stopped by
     * the caller (CarMedia.stopAll).
     */
    fun closeAppsForCarGone() = main.post {
        if (!inApp) return@post
        logger.log("car gone -- closing ${mode.name.lowercase()}")
        mode = Mode.STATUS
        screen = CarScreen.CLOSED
        showCurrent()
    }

    fun release() = main.post {
        main.removeCallbacks(themeTick)
        if (themeWatching) {
            themeWatching = false
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).unregisterOnSharedPreferenceChangeListener(themePrefs)
        }
        mirror?.end()
        presentation?.dismiss()
        presentation = null
        carDisplay?.release()
        carDisplay = null
    }
}

/** Two taps on the car within this many ms. */
private const val DOUBLE_TAP_MS = 450L
