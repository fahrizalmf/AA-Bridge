package dev.caraalink.video

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The phone's own screen, mirrored into the car's encoder surface.
 *
 * Android Auto does not allow video apps, so YouTube and the like are shown this way instead: the system
 * mirrors the whole phone screen (MediaProjection, the same API screen recorders use), sound keeps going
 * over Bluetooth as before. Only one projection display is ever created: from Android 14 a projection
 * allows a single createVirtualDisplay, so a new encoder surface is swapped in with setSurface/resize.
 * Main thread only.
 */
class PhoneMirror(
    private val context: Context,
    private val projection: MediaProjection,
    private val onEnded: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var display: VirtualDisplay? = null
    private var ended = false
    var width = 0
        private set
    var height = 0
        private set

    private val callback = object : MediaProjection.Callback() {
        // The owner tapped "Stop" in the status bar, or another app took the projection.
        override fun onStop() {
            main.post { end() }
        }
    }

    init {
        // Android 14 throws from createVirtualDisplay if no callback is registered first.
        projection.registerCallback(callback, main)
    }

    fun attach(surface: Surface, w: Int, h: Int, dpi: Int) {
        if (ended) return
        width = w
        height = h
        val d = display
        if (d == null) {
            display = runCatching {
                projection.createVirtualDisplay(
                    "AA Bridge mirror", w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main,
                )
            }.getOrNull()
            if (display == null) end()
        } else {
            d.resize(w, h, dpi)
            d.surface = surface
        }
    }

    /** Phone screen size as it is right now (it changes when YouTube turns full screen). */
    fun phoneSize(): Pair<Int, Int> {
        val dm = context.getSystemService(DisplayManager::class.java)
        val p = android.graphics.Point()
        @Suppress("DEPRECATION")
        dm.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(p)
        return p.x to p.y
    }

    fun end() {
        if (ended) return
        ended = true
        display?.release()
        display = null
        runCatching { projection.unregisterCallback(callback) }
        runCatching { projection.stop() }
        state.value = false
        onEnded()
    }

    companion object {
        private val state = MutableStateFlow(false)

        /** True while the car shows the phone screen; the home screen watches it. */
        val active: StateFlow<Boolean> get() = state

        internal fun markActive() {
            state.value = true
        }
    }
}
