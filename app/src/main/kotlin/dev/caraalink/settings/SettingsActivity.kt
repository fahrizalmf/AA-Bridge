package dev.caraalink.settings

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

class SettingsActivity : AppCompatActivity() {
    // The language chosen in Settings (Lang), not only the phone's.
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Lang.wrap(newBase))

    override fun applyOverrideConfiguration(overrideConfiguration: android.content.res.Configuration?) {
        Lang.applyTo(this, overrideConfiguration)
        super.applyOverrideConfiguration(overrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(dev.caraalink.R.string.settings)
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
            // A new language: show this page again in it (the phone Home follows when it comes back).
            if (key == Lang.PREF) {
                activity?.recreate()
                return@OnSharedPreferenceChangeListener
            }
            if (key == "auto_hotspot_watch") {
                val ctx = context ?: return@OnSharedPreferenceChangeListener
                if (AppSettings.autoHotspotWatch(ctx)) dev.caraalink.service.UsbLinkForegroundService.watchHotspot(ctx)
                else runCatching {
                    ctx.startService(android.content.Intent(ctx, dev.caraalink.service.UsbLinkForegroundService::class.java)
                        .setAction(dev.caraalink.service.UsbLinkForegroundService.ACTION_WATCH_HOTSPOT))
                }
                return@OnSharedPreferenceChangeListener
            }
            if (key in videoSettingKeys) {
                updateDpiSummary()
                val reconnect = dev.caraalink.aa.AaReconnectBus.onVideoSettingsChanged
                if (reconnect != null) {
                    Toast.makeText(requireContext(), getString(dev.caraalink.R.string.set_reconnecting_video), Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(context, (activity ?: context).getString(if (ok) dev.caraalink.R.string.set_photo_ok else dev.caraalink.R.string.set_photo_failed), Toast.LENGTH_SHORT).show()
                }
            }, "car-background").start()
        }

        private fun updateCarScreenSummaries() {
            val context = context ?: return
            findPreference<Preference>("youtube_account")?.summary =
                getString(if (dev.caraalink.youtube.YtAccount.isSignedIn()) dev.caraalink.R.string.set_yt_signed_in else dev.caraalink.R.string.set_yt_signed_out)
            val full = dev.caraalink.BuildConfig.TOUCH_CONTROL
            findPreference<Preference>("now_playing_access")?.summary = when {
                full && dev.caraalink.media.PhoneMedia.hasSessionAccess(context) -> getString(dev.caraalink.R.string.set_np_on)
                full -> getString(dev.caraalink.R.string.set_np_tap)
                else -> getString(dev.caraalink.R.string.set_np_spotify)
            }
        }

        private fun showNowPlayingHelp() {
            val context = requireContext()
            if (dev.caraalink.BuildConfig.TOUCH_CONTROL) {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                return
            }
            android.app.AlertDialog.Builder(context)
                .setTitle(dev.caraalink.R.string.pref_now_playing_from_music_apps)
                .setMessage(dev.caraalink.R.string.set_np_help_body)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }

        private fun youtubeAccount() {
            val context = requireContext()
            if (!dev.caraalink.youtube.YtAccount.isSignedIn()) {
                startActivity(Intent(context, dev.caraalink.youtube.YtSignInActivity::class.java))
                return
            }
            android.app.AlertDialog.Builder(context)
                .setTitle(dev.caraalink.R.string.pref_youtube_account)
                .setMessage(dev.caraalink.R.string.set_sign_out_q)
                .setPositiveButton(dev.caraalink.R.string.set_sign_out) { _, _ ->
                    dev.caraalink.youtube.YtAccount.signOut()
                    updateCarScreenSummaries()
                }
                .setNegativeButton(android.R.string.cancel, null)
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
                    if (learned.isEmpty()) getString(dev.caraalink.R.string.set_keys_none)
                    else getString(dev.caraalink.R.string.set_keys_taught, learned.entries.joinToString { "${it.value.label()} = ${dev.caraalink.link.ButtonIds.describe(it.key)}" }),
                )
                if (last != null) add(getString(dev.caraalink.R.string.set_keys_last, dev.caraalink.link.ButtonIds.describe(last.first)))
                add(getString(dev.caraalink.R.string.set_keys_howto))
            }
            findPreference<Preference>("car_keys_learn")?.summary = lines.joinToString("\n")
        }

        private fun dev.caraalink.link.MediaAction.label() = when (this) {
            dev.caraalink.link.MediaAction.NEXT -> getString(dev.caraalink.R.string.set_action_next)
            dev.caraalink.link.MediaAction.PREVIOUS -> getString(dev.caraalink.R.string.set_action_previous)
            dev.caraalink.link.MediaAction.PLAY_PAUSE -> getString(dev.caraalink.R.string.set_action_playpause)
        }

        private fun showCarKeysDialog() {
            val context = requireContext()
            val actions = dev.caraalink.link.MediaAction.values()
            val items = actions.map { getString(dev.caraalink.R.string.set_keys_teach, it.label()) } + getString(dev.caraalink.R.string.set_keys_forget)
            android.app.AlertDialog.Builder(context)
                .setTitle(dev.caraalink.R.string.pref_steering_wheel_buttons)
                .setItems(items.toTypedArray()) { _, which ->
                    if (which == actions.size) {
                        AppSettings.setLearnedButtons(context, emptyMap())
                        updateCarKeysSummary()
                        Toast.makeText(context, dev.caraalink.R.string.set_keys_forgotten, Toast.LENGTH_SHORT).show()
                    } else {
                        learnKey(actions[which])
                    }
                }
                .setNegativeButton(dev.caraalink.R.string.set_close, null)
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
            val heardAtStart = buttons.heard
            var prompt = getString(dev.caraalink.R.string.set_keys_press, action.label())
            // What the owner can check without a log: connected to the car, the car's Bluetooth audio, and
            // whether anything at all arrives while pressing (a screenshot of this tells which way is missing).
            val status: () -> String = {
                val car = dev.caraalink.connection.ConnectionStateHolder.snapshot.phase == dev.caraalink.connection.ConnectionPhase.STREAMING
                val am = context.getSystemService(android.media.AudioManager::class.java)
                val btAudio = am?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                    ?.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }?.productName?.toString()
                val count = buttons.heard - heardAtStart
                listOf(
                    getString(dev.caraalink.R.string.set_keys_status_car, getString(if (car) dev.caraalink.R.string.set_keys_yes else dev.caraalink.R.string.set_keys_no)),
                    getString(dev.caraalink.R.string.set_keys_status_bt, btAudio ?: getString(dev.caraalink.R.string.set_keys_no)),
                    getString(dev.caraalink.R.string.set_keys_status_heard, count,
                        if (count > 0) dev.caraalink.link.ButtonIds.describe(buttons.lastHeard.orEmpty()) else "-"),
                ).joinToString("\n")
            }
            val finish: (String) -> Unit = finish@{ message ->
                if (finished) return@finish
                finished = true
                buttons.cancelLearning()
                bt.stop()
                main.removeCallbacksAndMessages(null)
                dialog?.dismiss()
                if (isAdded) {
                    updateCarKeysSummary()
                    android.app.AlertDialog.Builder(context).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
                }
            }
            buttons.onLearned = { id, learnedAction ->
                main.post { finish(context.getString(dev.caraalink.R.string.set_keys_learned, learnedAction.label(), dev.caraalink.link.ButtonIds.describe(id))) }
            }
            buttons.onFirstPress = { id ->
                main.post {
                    prompt = context.getString(dev.caraalink.R.string.set_keys_first, dev.caraalink.link.ButtonIds.describe(id))
                    if (!finished) dialog?.setMessage(prompt + "\n\n" + status())
                }
            }
            bt.start()
            buttons.startLearning(action)
            dialog = android.app.AlertDialog.Builder(context)
                .setTitle(getString(dev.caraalink.R.string.set_keys_teach, action.label()))
                .setMessage(prompt + "\n\n" + status())
                .setNegativeButton(android.R.string.cancel) { _, _ -> finish(context.getString(dev.caraalink.R.string.set_cancelled)) }
                .setCancelable(false)
                .show()
            val watch = object : Runnable {
                override fun run() {
                    if (finished) return
                    if (!buttons.isLearning()) {
                        finish(context.getString(dev.caraalink.R.string.set_keys_nothing) + "\n\n" + status())
                        return
                    }
                    dialog?.setMessage(prompt + "\n\n" + status())
                    main.postDelayed(this, 500)
                }
            }
            main.postDelayed(watch, 250)
        }

        private fun showCarProfilesDialog() {
            val context = requireContext()
            val profiles = CarProfiles.listProfiles(context)
            val items = (profiles + getString(dev.caraalink.R.string.set_profiles_save_as)).toTypedArray()
            android.app.AlertDialog.Builder(context)
                .setTitle(dev.caraalink.R.string.pref_car_profiles)
                .setItems(items) { _, index ->
                    if (index == profiles.size) {
                        promptSaveProfile()
                    } else {
                        showProfileActionsDialog(profiles[index])
                    }
                }
                .setNegativeButton(dev.caraalink.R.string.set_close, null)
                .show()
        }

        private fun promptSaveProfile() {
            val context = requireContext()
            val input = android.widget.EditText(context).apply { hint = getString(dev.caraalink.R.string.set_profiles_hint) }
            android.app.AlertDialog.Builder(context)
                .setTitle(dev.caraalink.R.string.set_profiles_save_title)
                .setView(input)
                .setPositiveButton(dev.caraalink.R.string.set_save) { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isNotEmpty()) {
                        CarProfiles.saveProfile(context, name)
                        Toast.makeText(context, getString(dev.caraalink.R.string.set_profiles_saved, name), Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        private fun showProfileActionsDialog(name: String) {
            val context = requireContext()
            android.app.AlertDialog.Builder(context)
                .setTitle(name)
                .setItems(arrayOf(getString(dev.caraalink.R.string.set_load), getString(dev.caraalink.R.string.set_delete))) { _, which ->
                    if (which == 0) {
                        CarProfiles.loadProfile(context, name)
                        Toast.makeText(context, getString(dev.caraalink.R.string.set_profiles_loaded, name), Toast.LENGTH_SHORT).show()
                    } else {
                        CarProfiles.deleteProfile(context, name)
                        Toast.makeText(context, getString(dev.caraalink.R.string.set_profiles_deleted, name), Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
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
                getString(dev.caraalink.R.string.set_dpi_auto, config.density.toString())
            findPreference<Preference>("video_dpi_manual")?.summary =
                getString(dev.caraalink.R.string.set_dpi_manual, config.density.toString())
        }
    }
}
