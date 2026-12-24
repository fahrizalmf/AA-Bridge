package dev.caraalink.wireless

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import java.lang.reflect.Proxy
import java.util.concurrent.Executor

/**
 * Switches the phone's own Wi-Fi hotspot on and off. Android lets an ordinary app do this once the owner
 * grants it "Modify system settings" (and the mobile operator doesn't require its tethering check), through
 * the tethering service that isn't in the public SDK, hence the reflection.
 *
 * What it is for: a head unit that is already on the hotspot but whose phone-link app has stopped looking
 * (it only starts looking when its Wi-Fi connects) needs its Wi-Fi to connect again. Turning the hotspot off
 * and on does exactly what switching the head unit's Wi-Fi off and on by hand did. It also turns the
 * hotspot on when the car's Bluetooth connects and off when the car goes off.
 *
 * Everything here fails softly: on a phone that refuses, the caller opens the hotspot settings instead.
 */
object HotspotControl {
    private const val TAG = "HotspotControl"
    private const val TETHERING_WIFI = 0
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var exempted = false

    /** Android 11+ with "Modify system settings" granted. */
    fun canControl(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Settings.System.canWrite(context)

    /** Opens the page where the owner grants "Modify system settings" to this app. */
    fun requestPermission(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    private fun exempt() {
        if (exempted) return
        exempted = runCatching { org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("L") }.getOrDefault(false)
    }

    private fun tethering(context: Context): Any? = runCatching { context.getSystemService("tethering") }.getOrNull()

    /** Turns the hotspot on; [done] (main thread) gets true once it is up, or false with a reason. */
    fun start(context: Context, done: (ok: Boolean, detail: String) -> Unit) {
        if (!canControl(context)) return done(false, "no permission (Modify system settings)")
        exempt()
        val tm = tethering(context) ?: return done(false, "no tethering service")
        try {
            val builderCls = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
            val builder = builderCls.getConstructor(Int::class.javaPrimitiveType).newInstance(TETHERING_WIFI)
            runCatching { builderCls.getMethod("setShouldShowEntitlementUi", Boolean::class.javaPrimitiveType).invoke(builder, false) }
            val request = builderCls.getMethod("build").invoke(builder)
            val requestCls = Class.forName("android.net.TetheringManager\$TetheringRequest")
            val callbackCls = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
            var answered = false
            val callback = Proxy.newProxyInstance(callbackCls.classLoader, arrayOf(callbackCls)) { proxy, method, args ->
                when (method.name) {
                    "onTetheringStarted" -> if (!answered) { answered = true; main.post { done(true, "started") } }
                    "onTetheringFailed" -> if (!answered) { answered = true; main.post { done(false, "refused (error ${args?.getOrNull(0)})") } }
                    "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                    "equals" -> return@newProxyInstance proxy === args?.getOrNull(0)
                    "toString" -> return@newProxyInstance "MFLinkTetheringCallback"
                }
                null
            }
            val executor = Executor { it.run() }
            tm.javaClass.getMethod("startTethering", requestCls, Executor::class.java, callbackCls)
                .invoke(tm, request, executor, callback)
            // Some phones never call back; the caller also watches the hotspot itself come up.
            main.postDelayed({ if (!answered) { answered = true; done(true, "asked (no answer)") } }, 6_000)
        } catch (e: Throwable) {
            Log.w(TAG, "start failed", e)
            done(false, (e.cause ?: e).javaClass.simpleName + ": " + ((e.cause ?: e).message ?: ""))
        }
    }

    /** Turns the hotspot off. True when the phone accepted the request. */
    fun stop(context: Context): Boolean {
        if (!canControl(context)) return false
        exempt()
        val tm = tethering(context) ?: return false
        return try {
            tm.javaClass.getMethod("stopTethering", Int::class.javaPrimitiveType).invoke(tm, TETHERING_WIFI)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "stop failed", e)
            false
        }
    }

    /**
     * Off, a short pause, and on again: the head unit drops off the hotspot and joins it afresh, which wakes
     * its phone-link app. [done] on the main thread.
     */
    fun restart(context: Context, done: (ok: Boolean, detail: String) -> Unit) {
        if (!stop(context)) return done(false, "could not turn the hotspot off")
        main.postDelayed({ start(context, done) }, 2_500)
    }
}
