package dev.caraalink.video

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.JavascriptInterface
import android.webkit.WebView

/**
 * A WebView for the car screen that never asks for the phone's keyboard. Android opens its keyboard on the
 * phone, not on the car (an app's private display gets none), so a tap in a search box or a sign-in field
 * used to bring up a keyboard nobody in the car could see. The car's own keyboard ([CarWebKeyboard]) types
 * into the page instead.
 */
class CarWebView(context: Context) : WebView(context) {
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = null
    override fun onCheckIsTextEditor(): Boolean = false
}

/**
 * Android's keyboard layout at the bottom of the car screen, typing into whatever field of the page has the
 * focus: search boxes, user names, passwords. It opens by itself when a field is tapped (the page tells it,
 * see [install]) and closes with its hide key, the car's Back, or when the field loses the focus.
 */
class CarWebKeyboard(
    private val context: Context,
    private val web: WebView,
    /** Called with the keyboard's view to show it, or null to take it away. */
    private val onShow: (View?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var shown: View? = null
    val isShown get() = shown != null

    /** The page calls these (focus moved into / out of a text field). */
    inner class Bridge {
        @JavascriptInterface fun show() = main.post { open() }.let { }
        @JavascriptInterface fun hide() = main.post { close() }.let { }
    }

    /** Adds the bridge to [web]; call [inject] when each page has loaded. */
    @SuppressLint("JavascriptInterface", "AddJavascriptInterface")
    fun install() {
        web.addJavascriptInterface(Bridge(), BRIDGE)
    }

    /** Watches the page for taps and focus in text fields (idempotent: once per document). */
    fun inject() {
        web.evaluateJavascript(JS_WATCH, null)
    }

    /**
     * How keys reach the page. Real key presses first (what a USB keyboard does): pages with one box per
     * digit -- Netflix's profile PIN -- only take those, and with text typed in by script they sent a broken
     * PIN ("Something went wrong. Please try the last step again"). If the first press doesn't change the
     * field, the page doesn't take key presses here and the text is typed in by script from then on.
     */
    private var useKeys: Boolean? = null
    private val keyMap by lazy { android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) }

    private fun sendKeys(events: Array<android.view.KeyEvent>) {
        web.requestFocus()
        for (e in events) web.dispatchKeyEvent(e)
    }

    private fun sendKey(code: Int) = sendKeys(arrayOf(
        android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code),
        android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code),
    ))

    private fun jsInsert(text: String) = web.evaluateJavascript("($JS_INSERT)(${org.json.JSONObject.quote(text)})", null)

    private fun typeText(text: String) {
        val events = keyMap.getEvents(text.toCharArray())
        when {
            events == null || useKeys == false -> jsInsert(text)
            useKeys == true -> sendKeys(events)
            else -> web.evaluateJavascript(JS_FIELD) { beforeRaw ->
                val before = FieldState.parse(beforeRaw)
                sendKeys(events)
                main.postDelayed({
                    web.evaluateJavascript(JS_FIELD) { afterRaw ->
                        // Taken: the field grew, or the page moved on to the next box (one box per PIN digit).
                        useKeys = FieldState.parse(afterRaw).tookInput(before)
                        if (useKeys == false) jsInsert(text)
                    }
                }, 150)
            }
        }
    }

    fun open() {
        if (shown != null) return
        val keys = GboardKeys(
            context,
            onText = { text -> typeText(text) },
            onBackspace = { if (useKeys == true) sendKey(android.view.KeyEvent.KEYCODE_DEL) else web.evaluateJavascript(JS_BACKSPACE, null) },
            onEnter = {
                if (useKeys == true) {
                    // A real Enter submits forms the way the page expects.
                    sendKey(android.view.KeyEvent.KEYCODE_ENTER)
                } else {
                    web.evaluateJavascript(JS_ENTER) { result -> if (result?.contains("submit") == true) close() }
                }
            },
            onHide = { close() },
        )
        shown = keys.view
        onShow(keys.view)
        // Keep the field in sight above the keyboard.
        main.postDelayed({ web.evaluateJavascript(JS_SCROLL, null) }, 250)
    }

    fun close() {
        if (shown == null) return
        shown = null
        onShow(null)
    }

    companion object {
        private const val BRIDGE = "MFLinkKeyboard"

        private const val JS_WATCH = """(function(){
  if (window.__mflinkKbd) return; window.__mflinkKbd = 1;
  function editable(e){
    if (!e) return false;
    if (e.isContentEditable) return true;
    var t = (e.tagName || '').toLowerCase();
    if (t === 'textarea') return !e.readOnly && !e.disabled;
    if (t !== 'input' || e.readOnly || e.disabled) return false;
    var ty = (e.getAttribute('type') || 'text').toLowerCase();
    return ['text','search','email','password','tel','url','number'].indexOf(ty) >= 0;
  }
  document.addEventListener('focusin', function(ev){ if (editable(ev.target)) $BRIDGE.show(); }, true);
  document.addEventListener('click', function(ev){ if (editable(ev.target)) $BRIDGE.show(); }, true);
  document.addEventListener('focusout', function(){
    setTimeout(function(){ if (!editable(document.activeElement)) $BRIDGE.hide(); }, 250);
  }, true);
  if (editable(document.activeElement)) $BRIDGE.show();
})()"""

        /** Types text where the caret is; React-style pages (YouTube, Netflix, Google sign-in) see a real input event. */
        private const val JS_INSERT = """function(s){
  var e = document.activeElement; if (!e) return 'none';
  try { if (document.execCommand && document.execCommand('insertText', false, s)) return 'exec'; } catch (x) {}
  if ('value' in e) {
    var v = e.value || '', a = e.selectionStart, b = e.selectionEnd;
    if (a == null) { a = v.length; b = v.length; }
    var d = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e), 'value');
    var nv = v.slice(0, a) + s + v.slice(b);
    if (d && d.set) d.set.call(e, nv); else e.value = nv;
    try { e.selectionStart = e.selectionEnd = a + s.length; } catch (x) {}
    e.dispatchEvent(new Event('input', {bubbles: true}));
    return 'value';
  }
  return 'none';
}"""

        private const val JS_BACKSPACE = """(function(){
  var e = document.activeElement; if (!e) return 'none';
  try { if (document.execCommand && document.execCommand('delete', false)) return 'exec'; } catch (x) {}
  if ('value' in e) {
    var v = e.value || '', a = e.selectionStart, b = e.selectionEnd;
    if (a == null) { a = v.length; b = v.length; }
    if (a === b && a > 0) a = a - 1;
    var d = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e), 'value');
    var nv = v.slice(0, a) + v.slice(b);
    if (d && d.set) d.set.call(e, nv); else e.value = nv;
    try { e.selectionStart = e.selectionEnd = a; } catch (x) {}
    e.dispatchEvent(new Event('input', {bubbles: true}));
    return 'value';
  }
  return 'none';
})()"""

        /** Enter: the page's own key handler first; a form that nobody handled is submitted. */
        private const val JS_ENTER = """(function(){
  var e = document.activeElement; if (!e) return 'none';
  var o = {key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true};
  var free = e.dispatchEvent(new KeyboardEvent('keydown', o));
  e.dispatchEvent(new KeyboardEvent('keypress', o));
  e.dispatchEvent(new KeyboardEvent('keyup', o));
  if (free && e.form) {
    if (e.form.requestSubmit) e.form.requestSubmit(); else e.form.submit();
    return 'submit';
  }
  if (!free) return 'handled submit';
  return 'key';
})()"""

        /** "id:length" of the focused field (ids are given out here, so a move to the next box shows). */
        private const val JS_FIELD = """(function(){
  var e = document.activeElement; if (!e) return 'none';
  if (!e.__mflinkId) { window.__mflinkNext = (window.__mflinkNext || 0) + 1; e.__mflinkId = window.__mflinkNext; }
  var n = ('value' in e) ? (e.value || '').length : (e.textContent || '').length;
  return e.__mflinkId + ':' + n;
})()"""

        private const val JS_SCROLL = """(function(){
  var e = document.activeElement;
  if (e && e.scrollIntoView) try { e.scrollIntoView({block: 'center'}); } catch (x) { e.scrollIntoView(); }
})()"""
    }
}

/** The focused field before and after a key press, from [CarWebKeyboard]'s "id:length" probe. */
internal data class FieldState(val id: String?, val length: Int) {
    fun tookInput(before: FieldState): Boolean = id != null && (id != before.id || length > before.length)

    companion object {
        /** [raw] is evaluateJavascript's result: a JSON string such as "\"3:5\"". */
        fun parse(raw: String?): FieldState {
            val v = raw?.trim()?.removePrefix("\"")?.removeSuffix("\"") ?: return FieldState(null, -1)
            val i = v.indexOf(':')
            if (i <= 0) return FieldState(null, -1)
            return FieldState(v.substring(0, i), v.substring(i + 1).toIntOrNull() ?: -1)
        }
    }
}

/**
 * A top bar that gets out of the way: it hides itself a few seconds after the last touch, and comes back with
 * the small arrow in the corner or a tap along the top edge of the screen.
 */
class CarAutoBar(
    private val bar: View,
    private val showButton: View,
    private val hideAfterMs: Long = 5_000,
    private val onChange: (visible: Boolean) -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val hideNow = Runnable { set(false) }
    var visible = true
        private set

    fun show() {
        set(true)
        restart()
    }

    fun hide() {
        main.removeCallbacks(hideNow)
        set(false)
    }

    /** Any touch on the screen while the bar is up keeps it up a little longer. */
    fun touched() {
        if (visible) restart()
    }

    /** Stays up while something needs it (the keyboard is open, the page is loading). */
    fun hold() {
        main.removeCallbacks(hideNow)
        set(true)
    }

    fun stop() = main.removeCallbacks(hideNow)

    private fun restart() {
        main.removeCallbacks(hideNow)
        main.postDelayed(hideNow, hideAfterMs)
    }

    private fun set(show: Boolean) {
        if (visible == show && bar.visibility == (if (show) View.VISIBLE else View.GONE)) return
        visible = show
        bar.visibility = if (show) View.VISIBLE else View.GONE
        showButton.visibility = if (show) View.GONE else View.VISIBLE
        onChange(show)
    }
}
