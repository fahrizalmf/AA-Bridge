package dev.caraalink.update

import android.app.AlertDialog
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import dev.caraalink.BuildConfig
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.settings.AppSettings
import dev.caraalink.settings.Lang
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Updates over the air from this app's own GitHub repo: every build on GitHub Actions is published as a
 * Release tagged "build-<versionCode>" with the APKs attached (see .github/workflows/android-ci.yml).
 * "Check for updates" compares that number with the installed one, downloads the matching APK (normal or
 * full build) and hands it to Android's installer. Android always asks the owner to confirm an install,
 * and the first time asks to allow this app to install apps; after that it is one tap per update.
 */
object UpdateChecker {
    private const val CHANNEL_ID = "app_updates"
    private const val NOTIFICATION_ID = 4
    private const val AUTO_EVERY_MS = 12 * 60 * 60_000L

    data class UpdateInfo(val versionCode: Int, val title: String, val notes: String, val htmlUrl: String, val apkUrl: String?)

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private fun logger(context: Context) = DiagnosticLogger(context, "update-checker")
    private fun str(context: Context, id: Int, vararg args: Any?) = Lang.str(context, id, *args)

    /** On opening the app, at most every 12 hours: silent unless something newer exists. */
    fun checkIfDue(context: Context) {
        if (!AppSettings.updateAutoCheck(context) || BuildConfig.UPDATE_REPO.isBlank()) return
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("update_last_check", 0L) < AUTO_EVERY_MS) return
        prefs.edit().putLong("update_last_check", now).apply()
        checkNow(context, manual = false)
    }

    /** [manual]: say so when there is nothing new or the check failed; a newer build always asks. */
    fun checkNow(context: Context, manual: Boolean) {
        if (BuildConfig.UPDATE_REPO.isBlank()) {
            if (manual) toast(context, str(context, R.string.update_no_repo))
            return
        }
        if (manual) toast(context, str(context, R.string.update_checking))
        Thread({
            val result = runCatching { latest(BuildConfig.UPDATE_REPO) }
            val info = result.getOrNull()
            logger(context).log("update check (${BuildConfig.UPDATE_REPO}, installed ${BuildConfig.VERSION_CODE}): " +
                (result.exceptionOrNull()?.toString() ?: info?.let { "build ${it.versionCode} available" } ?: "up to date"))
            main.post {
                when {
                    result.isFailure -> if (manual) toast(context, str(context, R.string.update_failed, result.exceptionOrNull()?.message ?: "?"))
                    info != null && info.versionCode > BuildConfig.VERSION_CODE -> prompt(context, info)
                    manual -> toast(context, str(context, R.string.update_latest, BuildConfig.VERSION_NAME))
                }
            }
        }, "UpdateChecker").start()
    }

    /** The newest release, or null when the repo has none yet (GitHub answers 404). */
    private fun latest(repo: String): UpdateInfo? {
        val body = get("https://api.github.com/repos/$repo/releases/latest") ?: return null
        return parse(body, BuildConfig.TOUCH_CONTROL)
    }

    /** A release's build number (from its tag "build-123") and the APK for this kind of build. */
    internal fun parse(json: String, full: Boolean): UpdateInfo? {
        val o = JSONObject(json)
        val tag = o.optString("tag_name")
        val code = tagVersionCode(tag) ?: return null
        val assets = o.optJSONArray("assets")
        val apks = (0 until (assets?.length() ?: 0)).mapNotNull { i ->
            val a = assets!!.optJSONObject(i) ?: return@mapNotNull null
            val name = a.optString("name")
            if (name.endsWith(".apk")) name to a.optString("browser_download_url") else null
        }
        val wanted = apks.firstOrNull { (name, _) -> name.contains("full", ignoreCase = true) == full } ?: apks.firstOrNull()
        return UpdateInfo(code, o.optString("name").ifBlank { tag }, o.optString("body"), o.optString("html_url"), wanted?.second)
    }

    internal fun tagVersionCode(tag: String): Int? = Regex("""^build-(\d+)$""").find(tag.trim())?.groupValues?.get(1)?.toIntOrNull()

    private fun get(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        return try {
            when (conn.responseCode) {
                in 200..299 -> conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                404 -> null
                else -> error("HTTP ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    private fun prompt(context: Context, info: UpdateInfo) {
        notify(context, info)
        val activity = context as? android.app.Activity ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle(str(context, R.string.update_available, info.versionCode))
            .setMessage(str(context, R.string.update_question, BuildConfig.VERSION_NAME))
            .setPositiveButton(str(context, R.string.update_install)) { _, _ ->
                if (info.apkUrl != null) startInstall(activity, info) else openPage(context, info.htmlUrl)
            }
            .setNegativeButton(str(context, R.string.update_later), null)
            .show()
    }

    private fun openPage(context: Context, url: String) =
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    /**
     * Android asks once whether this app may install apps; without that, the owner is sent to that switch
     * first and taps Install again afterwards.
     */
    private fun startInstall(context: Context, info: UpdateInfo) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            toast(context, str(context, R.string.update_allow_install))
            runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        download(context, info)
    }

    /** DownloadManager (survives leaving the app, shows its own progress), then Android's installer. */
    private fun download(context: Context, info: UpdateInfo) {
        val app = context.applicationContext
        val dir = File(app.getExternalFilesDir(null), "updates").apply { mkdirs() }
        val dest = File(dir, "update.apk")
        dest.delete()
        val request = DownloadManager.Request(Uri.parse(info.apkUrl))
            .setTitle(str(context, R.string.update_available, info.versionCode))
            .setDescription(str(context, R.string.update_downloading))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(dest))
        val manager = app.getSystemService(DownloadManager::class.java) ?: return
        val id = manager.enqueue(request)
        toast(context, str(context, R.string.update_downloading))
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return
                runCatching { app.unregisterReceiver(this) }
                if (!dest.exists() || dest.length() < 100_000) {
                    toast(app, str(app, R.string.update_download_failed))
                    logger(app).log("update download failed (${dest.length()} bytes)")
                    return
                }
                logger(app).log("update downloaded (${dest.length()} bytes) -- opening the installer")
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", dest)
                val install = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { app.startActivity(install) }.onFailure { toast(app, str(app, R.string.update_download_failed)) }
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            app, receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
        )
        logger(context).log("downloading build ${info.versionCode} from ${info.apkUrl}")
    }

    private fun notify(context: Context, info: UpdateInfo) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, str(context, R.string.update_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val intent = Intent(context, dev.caraalink.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle(str(context, R.string.update_available, info.versionCode))
            .setContentText(str(context, R.string.set_update_tap))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, n) }
    }
}
