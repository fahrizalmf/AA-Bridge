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

    /** Tethering's "no permission to change tethering": newer Android keeps hotspot switching for system apps. */
    private const val ERROR_NO_PERMISSION = 14

    /** Android 11+ with "Modify system settings" granted, on a phone that hasn't already refused. */
    fun canControl(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Settings.System.canWrite(context) &&
            dev.caraalink.settings.AppSettings.hotspotSwitchWorks(context) != false

    /** Worth asking the owner for "Modify system settings" at all (not on a phone that refused anyway). */
    fun worthAsking(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && dev.caraalink.settings.AppSettings.hotspotSwitchWorks(context) != false

    /** This phone refused to let the app switch its hotspot even with the permission. */
    fun refused(context: Context): Boolean = dev.caraalink.settings.AppSettings.hotspotSwitchWorks(context) == false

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

    /**
     * Turns the hotspot on; [done] (main thread) gets true once it is up, or false with a reason. Tried a second
     * time as a plain request when refused with error 14; refused again, the phone is remembered as one that
     * doesn't let apps switch the hotspot, and the app stops trying (and never switches it off first).
     */
    fun start(context: Context, done: (ok: Boolean, detail: String) -> Unit) {
        if (!canControl(context)) return done(false, "no permission (Modify system settings)")
        val app = context.applicationContext
        request(app, plain = false) { ok, code, detail ->
            if (ok) {
                dev.caraalink.settings.AppSettings.setHotspotSwitchWorks(app, true)
                done(true, detail)
            } else if (code == ERROR_NO_PERMISSION) {
                request(app, plain = true) { ok2, code2, detail2 ->
                    if (ok2) dev.caraalink.settings.AppSettings.setHotspotSwitchWorks(app, true)
                    else if (code2 == ERROR_NO_PERMISSION) dev.caraalink.settings.AppSettings.setHotspotSwitchWorks(app, false)
                    done(ok2, detail2)
                }
            } else {
                done(false, detail)
            }
        }
    }

    /** One startTethering call; [plain] leaves out the "no entitlement screen" option some phones reserve for system apps. */
    private fun request(context: Context, plain: Boolean, done: (ok: Boolean, code: Int, detail: String) -> Unit) {
        exempt()
        val tm = tethering(context) ?: return done(false, -1, "no tethering service")
        try {
            val builderCls = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
            val builder = builderCls.getConstructor(Int::class.javaPrimitiveType).newInstance(TETHERING_WIFI)
            if (!plain) runCatching { builderCls.getMethod("setShouldShowEntitlementUi", Boolean::class.javaPrimitiveType).invoke(builder, false) }
            val request = builderCls.getMethod("build").invoke(builder)
            val requestCls = Class.forName("android.net.TetheringManager\$TetheringRequest")
            val callbackCls = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
            var answered = false
            val callback = Proxy.newProxyInstance(callbackCls.classLoader, arrayOf(callbackCls)) { proxy, method, args ->
                when (method.name) {
                    "onTetheringStarted" -> if (!answered) { answered = true; main.post { done(true, 0, "started") } }
                    "onTetheringFailed" -> if (!answered) {
                        answered = true
                        val code = (args?.getOrNull(0) as? Int) ?: -1
                        main.post { done(false, code, "refused (error $code)") }
                    }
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
            main.postDelayed({ if (!answered) { answered = true; done(true, 0, "asked (no answer)") } }, 6_000)
        } catch (e: Throwable) {
            Log.w(TAG, "start failed", e)
            val cause = e.cause ?: e
            // A SecurityException is the same refusal as error 14, said differently.
            done(false, if (cause is SecurityException) ERROR_NO_PERMISSION else -1, cause.javaClass.simpleName + ": " + (cause.message ?: ""))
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
        if (!canControl(context)) return done(false, "this phone doesn't let apps switch the hotspot")
        // Never switch it off on a phone where switching it back on hasn't been seen to work: asking to turn on
        // a hotspot that is already on is harmless, and tells whether this phone allows it at all.
        if (dev.caraalink.settings.AppSettings.hotspotSwitchWorks(context) != true) {
            return start(context) { ok, detail ->
                if (ok && dev.caraalink.settings.AppSettings.hotspotSwitchWorks(context) == true) restart(context, done)
                else done(false, detail)
            }
        }
        if (!stop(context)) return done(false, "could not turn the hotspot off")
        main.postDelayed({ start(context, done) }, 2_500)
    }
}
