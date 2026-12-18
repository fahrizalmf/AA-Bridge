package dev.caraalink.settings

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(android.R.id.content, RootPreferenceFragment())
                .commit()
        }
    }

    class RootPreferenceFragment : PreferenceFragmentCompat() {

        // AA has no mid-session resolution/DPI renegotiation (confirmed --
        // see claude/roadmap.md): the only way a changed setting here takes
        // effect on an already-running AA session is a full reconnect,
        // which CarSession arms dev.caraalink.aa.AaReconnectBus to do.
        private val videoSettingKeys = setOf(
            "car_orientation", "video_resolution_mode", "video_resolution_custom_width",
            "video_resolution_custom_height", "video_frame_rate", "video_dpi_auto", "video_dpi_manual",
            "aa_auto_crop", "video_downscale_720p", "video_quality",
        )
        private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in videoSettingKeys) {
                updateDpiSummary()
                val reconnect = dev.caraalink.aa.AaReconnectBus.onVideoSettingsChanged
                if (reconnect != null) {
                    Toast.makeText(requireContext(), "Reconnecting Android Auto with the new setting…", Toast.LENGTH_SHORT).show()
                    reconnect()
                }
            }
        }

        /** Settings > Car screen > Use a photo: copied in, at most full-HD, turned upright. */
        private val pickPhoto = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) savePhoto(uri)
        }

        override fun onResume() {
            super.onResume()
            preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(prefsListener)
            updateCarScreenSummaries()
        }

        private fun savePhoto(uri: android.net.Uri) {
            val context = requireContext().applicationContext
            Thread({
                val ok = runCatching {
                    val source = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
                    val bmp = android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                        val longest = maxOf(info.size.width, info.size.height)
                        if (longest > 1920) {
                            val scale = 1920f / longest
                            decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                        }
                    }
                    dev.caraalink.video.CarBackgrounds.photoFile(context).outputStream().use {
                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it)
                    }
                }.isSuccess
                activity?.runOnUiThread {
                    if (ok) {
                        AppSettings.setCarBackground(context, "photo")
                        findPreference<androidx.preference.ListPreference>("car_background")?.value = "photo"
                    }
                    Toast.makeText(context, if (ok) "Photo set as the car background" else "Couldn't use that photo", Toast.LENGTH_SHORT).show()
                }
            }, "car-background").start()
        }

        private fun updateCarScreenSummaries() {
            val context = context ?: return
            findPreference<Preference>("youtube_account")?.summary =
                if (dev.caraalink.youtube.YtAccount.isSignedIn()) "Signed in. Tap to sign out" else "Not signed in. Tap to sign in (on this phone)"
            val full = dev.caraalink.BuildConfig.TOUCH_CONTROL
            findPreference<Preference>("now_playing_access")?.summary = when {
                full && dev.caraalink.media.PhoneMedia.hasSessionAccess(context) -> "On: Spotify, YouTube Music and any music app"
                full -> "Tap to allow notification access (needed to see which app plays)"
                else -> "Spotify: turn on its Device broadcast status. Tap for YouTube Music"
            }
        }

        private fun showNowPlayingHelp() {
            val context = requireContext()
            if (dev.caraalink.BuildConfig.TOUCH_CONTROL) {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                return
            }
            android.app.AlertDialog.Builder(context)
                .setTitle("Now playing from music apps")
                .setMessage(
                    "Spotify: open Spotify › Settings › (Playback / Device) › turn on \"Device broadcast status\". " +
                        "The car Home then shows the song, artist and cover.\n\n" +
                        "YouTube Music and other apps: Android only tells an app what other apps play when it has " +
                        "notification access, and Play Protect blocks installing a downloaded app that asks for it in " +
                        "Indonesia when it comes from a browser, chat app or file manager. Install the full build instead " +
                        "(app-full-adb from GitHub Actions) from a computer with \"adb install -r app-debugTouch.apk\" " +
                        "(not blocked), then come back here and allow notification access.\n\n" +
                        "Without either, the car Home still shows \"Music on your phone\" with working buttons.",
                )
                .setPositiveButton("OK", null)
                .show()
        }

        private fun youtubeAccount() {
            val context = requireContext()
            if (!dev.caraalink.youtube.YtAccount.isSignedIn()) {
                startActivity(Intent(context, dev.caraalink.youtube.YtSignInActivity::class.java))
                return
            }
            android.app.AlertDialog.Builder(context)
                .setTitle("YouTube account")
                .setMessage("Sign out of YouTube on the car?")
                .setPositiveButton("Sign out") { _, _ ->
                    dev.caraalink.youtube.YtAccount.signOut()
                    updateCarScreenSummaries()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        override fun onPause() {
            preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(prefsListener)
            super.onPause()
        }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(dev.caraalink.R.xml.root_preferences, rootKey)
            updateDpiSummary()

            findPreference<Preference>("developer_tools")?.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), dev.caraalink.diagnostics.DeveloperToolsActivity::class.java))
                true
            }
            findPreference<Preference>("car_profiles")?.setOnPreferenceClickListener {
                showCarProfilesDialog()
                true
            }
            findPreference<Preference>("car_keys_learn")?.setOnPreferenceClickListener {
                showCarKeysDialog()
                true
            }
            findPreference<Preference>("car_background_photo")?.setOnPreferenceClickListener {
                pickPhoto.launch(
                    androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
                true
            }
            findPreference<Preference>("now_playing_access")?.setOnPreferenceClickListener {
                showNowPlayingHelp()
                true
            }
            findPreference<Preference>("youtube_account")?.setOnPreferenceClickListener {
                youtubeAccount()
                true
            }
            updateCarKeysSummary()
            findPreference<Preference>("check_for_updates_now")?.setOnPreferenceClickListener {
                dev.caraalink.update.UpdateChecker.checkNow(requireContext(), manual = true)
                true
            }
        }

        private fun updateCarKeysSummary() {
            val learned = AppSettings.learnedButtons(requireContext())
            val last = dev.caraalink.link.CarButtons.lastSignal
            val lines = buildList {
                add(
                    if (learned.isEmpty()) "Nothing taught yet (Bluetooth next/previous work by default)"
                    else "Taught: " + learned.entries.joinToString { "${it.value.label()} = ${dev.caraalink.link.ButtonIds.describe(it.key)}" },
                )
                if (last != null) add("Last signal from the car: ${dev.caraalink.link.ButtonIds.describe(last.first)}")
                add("Connect to the car, tap here, and press the steering-wheel button twice")
            }
            findPreference<Preference>("car_keys_learn")?.summary = lines.joinToString("\n")
        }

        private fun dev.caraalink.link.MediaAction.label() = when (this) {
            dev.caraalink.link.MediaAction.NEXT -> "Next"
            dev.caraalink.link.MediaAction.PREVIOUS -> "Previous"
            dev.caraalink.link.MediaAction.PLAY_PAUSE -> "Play/Pause"
        }

        private fun showCarKeysDialog() {
            val context = requireContext()
            val actions = dev.caraalink.link.MediaAction.values()
            val items = actions.map { "Teach ${it.label()}" } + "Forget taught buttons"
            android.app.AlertDialog.Builder(context)
                .setTitle("Steering wheel buttons")
                .setItems(items.toTypedArray()) { _, which ->
                    if (which == actions.size) {
                        AppSettings.setLearnedButtons(context, emptyMap())
                        updateCarKeysSummary()
                        Toast.makeText(context, "Taught buttons forgotten", Toast.LENGTH_SHORT).show()
                    } else {
                        learnKey(actions[which])
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }

        /**
         * Records a steering-wheel button from every way a head unit can send one at once: CarbitLink key
         * and screen events, EasyConnection (PXC) and mirror control messages, and Bluetooth media buttons
         * (a temporary media session makes sure Bluetooth's go to AA Bridge while recording). The owner
         * presses twice; what arrived both times is the button (ButtonLearner).
         */
        private fun learnKey(action: dev.caraalink.link.MediaAction) {
            val context = requireContext()
            val buttons = dev.caraalink.link.CarButtons
            val logger = dev.caraalink.diagnostics.DiagnosticLogger(context, "steering")
            val bt = dev.caraalink.link.BtMediaButtons(context.applicationContext, logger)
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            var dialog: android.app.AlertDialog? = null
            var finished = false
            val finish: (String) -> Unit = finish@{ message ->
                if (finished) return@finish
                finished = true
                buttons.cancelLearning()
                bt.stop()
                main.removeCallbacksAndMessages(null)
                dialog?.dismiss()
                if (isAdded) {
                    updateCarKeysSummary()
                    android.app.AlertDialog.Builder(context).setMessage(message).setPositiveButton("OK", null).show()
                }
            }
            buttons.onLearned = { id, learnedAction ->
                main.post { finish("${learnedAction.label()} is now: ${dev.caraalink.link.ButtonIds.describe(id)}.\n\nIt works for the radio, YouTube on the car, Android Auto and the phone's music.") }
            }
            buttons.onFirstPress = { id ->
                main.post { if (!finished) dialog?.setMessage("Got it (${dev.caraalink.link.ButtonIds.describe(id)}).\nPress the same button once more.") }
            }
            bt.start()
            buttons.startLearning(action)
            dialog = android.app.AlertDialog.Builder(context)
                .setTitle("Teach ${action.label()}")
                .setMessage("Press the ${action.label()} button on the steering wheel twice, a second apart (30 seconds).")
                .setNegativeButton("Cancel") { _, _ -> finish("Cancelled") }
                .setCancelable(false)
                .show()
            val watch = object : Runnable {
                override fun run() {
                    if (finished) return
                    if (!buttons.isLearning()) {
                        finish(
                            "Nothing came from the car twice in 30 seconds -- not over CarbitLink, EasyConnection or Bluetooth.\n\n" +
                                "Check that AA Bridge is connected to the car and the car's Bluetooth is connected to this phone, " +
                                "then try again. If it still fails, tap Send logs on the Home screen and share it.",
                        )
                        return
                    }
                    main.postDelayed(this, 250)
                }
            }
            main.postDelayed(watch, 250)
        }

        private fun showCarProfilesDialog() {
            val context = requireContext()
            val profiles = CarProfiles.listProfiles(context)
            val items = (profiles + "+ Save current settings as...").toTypedArray()
            android.app.AlertDialog.Builder(context)
                .setTitle("Car profiles")
                .setItems(items) { _, index ->
                    if (index == profiles.size) {
                        promptSaveProfile()
                    } else {
                        showProfileActionsDialog(profiles[index])
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }

        private fun promptSaveProfile() {
            val context = requireContext()
            val input = android.widget.EditText(context).apply { hint = "e.g. My Car" }
            android.app.AlertDialog.Builder(context)
                .setTitle("Save current settings as")
                .setView(input)
                .setPositiveButton("Save") { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isNotEmpty()) {
                        CarProfiles.saveProfile(context, name)
                        Toast.makeText(context, "Saved \"$name\"", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        private fun showProfileActionsDialog(name: String) {
            val context = requireContext()
            android.app.AlertDialog.Builder(context)
                .setTitle(name)
                .setItems(arrayOf("Load", "Delete")) { _, which ->
                    if (which == 0) {
                        CarProfiles.loadProfile(context, name)
                        Toast.makeText(context, "Loaded \"$name\" -- reconnecting if AA is active", Toast.LENGTH_SHORT).show()
                    } else {
                        CarProfiles.deleteProfile(context, name)
                        Toast.makeText(context, "Deleted \"$name\"", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        /**
         * Shows the actual computed density value so the owner can see what's
         * really being sent while calibrating manually -- empirically (not
         * the simple dp=px*density/160 model originally assumed), a HIGHER
         * declared density makes AA's UI look SMALLER on a real car screen,
         * confirmed from live testing. No confirmed correct target value
         * yet, so this doesn't change the formula, just makes the current
         * number visible instead of hidden.
         */
        private fun updateDpiSummary() {
            val context = requireContext()
            val config = dev.caraalink.aa.AaServiceDiscovery.configFromSettings(context)
            findPreference<androidx.preference.SwitchPreferenceCompat>("video_dpi_auto")?.summary =
                "Scale density to the chosen resolution (currently sending density=${config.density})"
            findPreference<Preference>("video_dpi_manual")?.summary =
                "Only used when auto-detect is off (currently sending density=${config.density})"
        }
    }
}
