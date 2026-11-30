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

        override fun onResume() {
            super.onResume()
            preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(prefsListener)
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
            updateCarKeysSummary()
            findPreference<Preference>("check_for_updates_now")?.setOnPreferenceClickListener {
                dev.caraalink.update.UpdateChecker.checkNow(requireContext(), manual = true)
                true
            }
        }

        private fun updateCarKeysSummary() {
            val learned = AppSettings.learnedCarKeys(requireContext())
            val last = dev.caraalink.link.CarKeyLearner.lastKey
            val lines = buildList {
                add(if (learned.isEmpty()) "Nothing taught yet" else "Taught: " + learned.entries.joinToString { "${it.value.label()} = ${it.key}" })
                if (last != null) add("Last button from the car: ${last.first}")
                add("Connect to the car, tap here, and press the button on the steering wheel")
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
                        AppSettings.setLearnedCarKeys(context, emptyMap())
                        updateCarKeysSummary()
                        Toast.makeText(context, "Taught buttons forgotten", Toast.LENGTH_SHORT).show()
                    } else {
                        learnKey(actions[which])
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }

        /** Waits for the next key the car sends; the car session binds it (see MediaKeys). */
        private fun learnKey(action: dev.caraalink.link.MediaAction) {
            val context = requireContext()
            val learner = dev.caraalink.link.CarKeyLearner
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val startedAt = android.os.SystemClock.elapsedRealtime()
            var dialog: android.app.AlertDialog? = null
            // Set from the car session's thread the moment a key is bound; the watcher below must not
            // report "nothing arrived" in the gap before the posted finish runs.
            val learned = java.util.concurrent.atomic.AtomicBoolean(false)
            var finished = false
            val finish: (String) -> Unit = finish@{ message ->
                if (finished) return@finish
                finished = true
                learner.onLearned = null
                learner.cancel()
                main.removeCallbacksAndMessages(null)
                dialog?.dismiss()
                if (isAdded) {
                    updateCarKeysSummary()
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }
            learner.onLearned = { result ->
                learned.set(true)
                main.post { finish("${result.action.label()} is now button ${result.code}") }
            }
            learner.start(action, startedAt)
            // HOME/BACK are reserved: offer() refuses them, so say so instead of waiting out the timeout.
            val watchReserved = object : Runnable {
                override fun run() {
                    if (learned.get() || finished) return
                    val now = android.os.SystemClock.elapsedRealtime()
                    val last = learner.lastKey
                    if (last != null && last.second > startedAt && dev.caraalink.link.CarKeys.isReserved(last.first)) {
                        finish("That button is the car's Home/Back and already closes Android Auto. Try another one.")
                        return
                    }
                    if (!learner.isLearning(now)) {
                        finish("No button arrived from the car. Is AA Bridge connected? Some cars send these buttons over Bluetooth instead.")
                        return
                    }
                    main.postDelayed(this, 250)
                }
            }
            dialog = android.app.AlertDialog.Builder(context)
                .setTitle("Teach ${action.label()}")
                .setMessage("Press the ${action.label()} button on the steering wheel now (20 seconds).")
                .setNegativeButton("Cancel") { _, _ -> finish("Cancelled") }
                .setCancelable(false)
                .show()
            main.postDelayed(watchReserved, 250)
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
