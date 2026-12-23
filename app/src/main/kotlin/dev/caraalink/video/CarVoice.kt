package dev.caraalink.video

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.settings.Lang

/**
 * Voice search on the car screen, like Android Auto's mic button: a listening panel over the screen while
 * Android's speech recogniser (Google's) listens through the phone's microphone, words appearing as they're
 * heard, then [onResult] with what was said. Indonesian by default; English titles are usually understood too.
 *
 * The microphone is the phone's: head units don't pass theirs to the phone outside calls.
 */
class CarVoice(
    private val context: Context,
    private val host: FrameLayout,
    private val logger: DiagnosticLogger,
    private val onResult: (String) -> Unit,
) {
    private var recognizer: SpeechRecognizer? = null
    private var overlay: View? = null
    private var heard: TextView? = null
    private var status: TextView? = null
    private var pulse: ValueAnimator? = null

    val isOpen get() = overlay != null

    fun start() {
        if (overlay != null) return
        showOverlay()
        val app = context.applicationContext
        when {
            app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                return fail(R.string.car_voice_no_mic)
            !SpeechRecognizer.isRecognitionAvailable(app) -> return fail(R.string.car_voice_unavailable)
        }
        val r = runCatching { SpeechRecognizer.createSpeechRecognizer(app) }.getOrNull() ?: return fail(R.string.car_voice_unavailable)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = setStatus(R.string.car_voice_listening)
            override fun onBeginningOfSpeech() = setStatus(R.string.car_voice_listening)
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() = setStatus(R.string.car_voice_thinking)
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                best(partialResults)?.let { heard?.text = it }
            }

            override fun onResults(results: Bundle?) {
                val text = best(results)
                logger.log("voice: heard '${text.orEmpty()}'")
                close()
                if (!text.isNullOrBlank()) onResult(text)
            }

            override fun onError(error: Int) {
                logger.log("voice: recogniser error $error")
                fail(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.car_voice_nothing
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> R.string.car_voice_network
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.car_voice_no_mic
                        else -> R.string.car_voice_unavailable
                    },
                )
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Lang.speechTag(context))
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        runCatching { r.startListening(intent) }.onFailure {
            logger.log("voice: could not start: $it")
            fail(R.string.car_voice_unavailable)
        }
    }

    fun close() {
        recognizer?.let { r -> runCatching { r.cancel(); r.destroy() } }
        recognizer = null
        pulse?.cancel()
        pulse = null
        overlay?.let { host.removeView(it) }
        overlay = null
    }

    private fun best(b: Bundle?): String? = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private fun setStatus(res: Int) {
        status?.text = Lang.str(context, res)
    }

    /** Says what went wrong and stays open a moment, so it can be read. */
    private fun fail(res: Int) {
        recognizer?.let { r -> runCatching { r.destroy() } }
        recognizer = null
        pulse?.cancel()
        status?.text = Lang.str(context, res)
        status?.setTextColor(CarUi.RED)
        val shown = overlay
        host.postDelayed({ if (overlay === shown) close() }, 3_500)
    }

    private fun showOverlay() {
        fun dp(v: Int) = CarUi.dp(context, v)
        val mic = FrameLayout(context).apply {
            background = CarUi.circle(CarUi.ACCENT)
            addView(android.widget.ImageView(context).apply {
                setImageResource(R.drawable.car_ic_mic)
                imageTintList = android.content.res.ColorStateList.valueOf(CarUi.ON_ACCENT)
            }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
        }
        val ring = View(context).apply { background = CarUi.circle(CarUi.ACCENT_SOFT) }
        val micBox = FrameLayout(context).apply {
            addView(ring, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER))
            addView(mic, FrameLayout.LayoutParams(dp(96), dp(96), Gravity.CENTER))
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(36), dp(28), dp(36), dp(24))
            background = CarUi.card(context, 32, CarUi.SHEET)
            addView(micBox, LinearLayout.LayoutParams(dp(150), dp(150)))
            val statusView = CarUi.text(context, Lang.str(context, R.string.car_voice_starting), 22f, CarUi.TEXT, bold = true).apply { gravity = Gravity.CENTER }
            status = statusView
            addView(statusView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            val heardView = CarUi.text(context, "", 26f, CarUi.ACCENT, bold = true).apply { gravity = Gravity.CENTER; maxLines = 2 }
            heard = heardView
            addView(heardView, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(CarUi.button(context, Lang.str(context, R.string.car_voice_cancel)) { close() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        }
        val view = FrameLayout(context).apply {
            setBackgroundColor(CarUi.SCRIM)
            isClickable = true
            addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        overlay = view
        host.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The ring breathes while listening.
        pulse = ValueAnimator.ofFloat(0.7f, 1f).apply {
            duration = 700
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { a ->
                val v = a.animatedValue as Float
                ring.scaleX = v
                ring.scaleY = v
                ring.alpha = 1.3f - v
            }
            start()
        }
    }
}
