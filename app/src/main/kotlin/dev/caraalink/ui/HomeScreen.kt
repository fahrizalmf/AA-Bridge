package dev.caraalink.ui

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.caraalink.R
import dev.caraalink.aa.AndroidAutoServer
import dev.caraalink.connection.CarLink
import dev.caraalink.connection.ConnectionSnapshot
import dev.caraalink.connection.ConnectionStateHolder
import dev.caraalink.connection.LanStep
import dev.caraalink.connection.WirelessPhase
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.service.UsbLinkForegroundService
import dev.caraalink.settings.AppSettings
import dev.caraalink.ui.theme.Dash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SERVER_POLL_MS = 2_000L

/** True while the screen is resumed: polls the head unit server every 2 s. */
@Composable
fun rememberServerRunning(): Boolean {
    var running by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                running = withContext(Dispatchers.IO) { AndroidAutoServer.isRunning() }
                delay(SERVER_POLL_MS)
            }
        }
    }
    return running
}

@Composable
private fun rememberConnection(): ConnectionSnapshot {
    var snapshot by remember { mutableStateOf(ConnectionStateHolder.snapshot) }
    DisposableEffect(Unit) {
        val main = Handler(Looper.getMainLooper())
        val listener: (ConnectionSnapshot) -> Unit = { s -> main.post { snapshot = s } }
        ConnectionStateHolder.addListener(listener)
        onDispose { ConnectionStateHolder.removeListener(listener) }
    }
    return snapshot
}

/** Accessibility can be switched on or off in Settings while we're away; read it again on every resume. */
@Composable
private fun rememberTouchControlOn(): Boolean {
    val context = LocalContext.current
    var on by remember { mutableStateOf(dev.caraalink.video.MirrorTouchService.isEnabled(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            on = dev.caraalink.video.MirrorTouchService.isEnabled(context)
        }
    }
    return on
}

/**
 * Phone screen on the car, for YouTube and other apps Android Auto won't run. Only offered with a car
 * connected: the picture goes into that car session's video stream.
 */
@Composable
private fun MirrorControls() {
    val context = LocalContext.current
    val mirroring by dev.caraalink.video.PhoneMirror.active.collectAsState()
    val touchOn = rememberTouchControlOn()
    if (mirroring) {
        Text(stringResource(R.string.mirror_active), style = MaterialTheme.typography.bodyMedium, color = Dash.Teal, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        AmberButton(stringResource(R.string.mirror_stop), { dev.caraalink.video.MirrorConsentActivity.stop(context) })
    } else {
        GlowButton(stringResource(R.string.mirror_start), { dev.caraalink.video.MirrorConsentActivity.start(context) })
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.mirror_hint), style = MaterialTheme.typography.bodySmall, color = Dash.Muted, textAlign = TextAlign.Center)
    }
    // Only builds that carry the accessibility service (debugTouch) can offer car-touch control.
    if (dev.caraalink.BuildConfig.TOUCH_CONTROL && !touchOn) {
        Spacer(Modifier.height(2.dp))
        DashLink(stringResource(R.string.mirror_touch_off)) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

/** The wordmark on screens without the settings gear. */
@Composable
fun BrandBar(modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 24.dp, vertical = 18.dp)) {
        Text(
            stringResource(R.string.app_name).uppercase(),
            color = Dash.Teal,
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.5.sp,
        )
        Byline()
    }
}

/** Starts the wireless search: the remembered car, or [address] when the driver picked one. */
fun startWireless(context: Context, address: String? = null, name: String? = null) {
    if (address == UsbLinkForegroundService.HOTSPOT_ADDRESS) return startHotspot(context)
    val intent = Intent(context, UsbLinkForegroundService::class.java).setAction(UsbLinkForegroundService.ACTION_START_WIRELESS)
    if (address != null) intent.putExtra(UsbLinkForegroundService.EXTRA_CAR_ADDRESS, address).putExtra(UsbLinkForegroundService.EXTRA_CAR_NAME, name)
    context.startForegroundService(intent)
}

/** For head units that join the phone's own hotspot instead of using Wi-Fi Direct. */
fun startHotspot(context: Context, mode: AppSettings.LanMode = AppSettings.lanMode(context), restartHotspot: Boolean = false) {
    val extra = if (mode == AppSettings.LanMode.SAME_WIFI) UsbLinkForegroundService.LAN_SAME_WIFI else UsbLinkForegroundService.LAN_HOTSPOT
    context.startForegroundService(
        Intent(context, UsbLinkForegroundService::class.java)
            .setAction(UsbLinkForegroundService.ACTION_START_HOTSPOT)
            .putExtra(UsbLinkForegroundService.EXTRA_LAN_MODE, extra)
            .putExtra(UsbLinkForegroundService.EXTRA_RESTART_HOTSPOT, restartHotspot),
    )
}

/** The phone's Reconnect: the service starts hotspot / same Wi-Fi over right away, last address first. */
fun reconnect(context: Context) {
    context.startForegroundService(Intent(context, UsbLinkForegroundService::class.java).setAction(UsbLinkForegroundService.ACTION_RECONNECT))
}

/**
 * Hotspot in one tap: start looking for the head unit and, if the phone's hotspot is still off, open the
 * hotspot settings; AA Bridge carries on by itself as soon as it's on.
 */
fun connectViaHotspot(context: Context, askedForControl: Boolean = false) {
    // With "Modify system settings" the app does the hotspot itself: on if it is off, off-and-on if it is on
    // (that is what made the head unit connect when done by hand). One tap, nothing else to do.
    if (dev.caraalink.wireless.HotspotControl.canControl(context) && AppSettings.hotspotFollowsCar(context)) {
        startHotspot(context, AppSettings.LanMode.HOTSPOT, restartHotspot = true)
        return
    }
    // Android 11+ without that permission yet: ask once, explaining why; "Not now" carries on by hand.
    // Not on a phone that already refused hotspot switching (error 14): there MFLink just waits for the hotspot.
    if (!askedForControl && dev.caraalink.wireless.HotspotControl.worthAsking(context) &&
        !Settings.System.canWrite(context) && AppSettings.hotspotFollowsCar(context)
    ) {
        android.app.AlertDialog.Builder(context)
            .setTitle(R.string.home_hotspot_ctl_title)
            .setMessage(R.string.hotspot_ctl_ask)
            .setPositiveButton(R.string.hotspot_ctl_allow) { _, _ -> dev.caraalink.wireless.HotspotControl.requestPermission(context) }
            .setNegativeButton(R.string.hotspot_ctl_not_now) { _, _ -> connectViaHotspot(context, askedForControl = true) }
            .show()
        return
    }
    startHotspot(context, AppSettings.LanMode.HOTSPOT)
    if (!dev.caraalink.wireless.HotspotFinder.networkUp(context, false)) {
        Toast.makeText(context, R.string.home_hotspot_turn_on_toast, Toast.LENGTH_LONG).show()
        openHotspotSettings(context)
    }
}

/** The phone's hotspot page; the screen's name differs by maker, so a few are tried. */
fun openHotspotSettings(context: Context) {
    val tries = listOf(
        Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
        Intent().setClassName("com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity"),
        Intent("android.settings.TETHER_SETTINGS"),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
    )
    for (i in tries) {
        if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
}

private fun retryWireless(context: Context, connection: ConnectionSnapshot) {
    if (connection.lanStep != null || AppSettings.lanLastUsed(context)) return reconnect(context)
    val car = carToRetry(connection, AppSettings.wirelessCar(context))
    startWireless(context, car?.address, car?.name)
}

private fun stopLink(context: Context) {
    context.startService(Intent(context, UsbLinkForegroundService::class.java).setAction(UsbLinkForegroundService.ACTION_STOP))
}

@Composable
fun HomeScreen(onOpenSettings: () -> Unit, onOpenNearby: () -> Unit, showSupportBanner: Boolean, onOpenSupport: () -> Unit) {
    val context = LocalContext.current
    val serverRunning = rememberServerRunning()
    val connection = rememberConnection()
    val carConnected = connection.phase.isCarConnected()
    var mode by remember { mutableStateOf(AppSettings.phoneMode(context)) }
    val aaMode = mode == AppSettings.MODE_AA
    val state = homeState(serverRunning, carConnected, connection.wireless, needsServer = aaMode)
    val searchName = carToRetry(connection, AppSettings.wirelessCar(context))?.name
    var customName by remember { mutableStateOf(AppSettings.carDisplayName(context)) }
    val carName = displayCarName(customName, connection.carName ?: searchName) ?: stringResource(R.string.home_your_car)
    var renaming by remember { mutableStateOf(false) }
    if (renaming) RenameCarDialog(customName ?: carName, onDismiss = { renaming = false }) { name ->
        AppSettings.setCarDisplayName(context, name)
        customName = AppSettings.carDisplayName(context)
        renaming = false
    }
    val alert = state == HomeState.NEEDS_TAP || state == HomeState.NOT_FOUND || state == HomeState.WIFI_OFF

    Column(
        Modifier
            .fillMaxSize()
            .dashGlow(
                when {
                    alert -> Dash.GlowAmber
                    state == HomeState.READY -> Dash.GlowIdle
                    else -> Dash.GlowTeal
                },
            )
            .systemBarsPadding(),
    ) {
        DashTopBar(onOpenSettings)
        ModeSwitch(aaMode) { aa ->
            mode = if (aa) AppSettings.MODE_AA else AppSettings.MODE_MEDIA
            AppSettings.setPhoneMode(context, mode)
        }
        if (showSupportBanner) SupportBanner(onOpenSupport, Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(8.dp))
            val rename = { renaming = true }
            when (state) {
                HomeState.READY -> CarHero(RingMode.IDLE, stringResource(R.string.ring_ready), onRename = rename)
                HomeState.SEARCHING -> CarHero(RingMode.SPIN, stringResource(R.string.ring_searching), onRename = rename)
                HomeState.CONNECTING -> CarHero(RingMode.SPIN, stringResource(R.string.ring_connecting), onRename = rename)
                HomeState.CONNECTED -> CarHero(RingMode.FULL, stringResource(R.string.ring_connected), onRename = rename)
                HomeState.NEEDS_TAP -> CarHero(RingMode.ALERT, stringResource(R.string.ring_needs_tap), onRename = rename)
                HomeState.NOT_FOUND -> CarHero(RingMode.ALERT, stringResource(R.string.ring_not_found), onRename = rename)
                HomeState.WIFI_OFF -> CarHero(RingMode.ALERT, stringResource(R.string.ring_wifi_off), onRename = rename)
            }
            Spacer(Modifier.height(18.dp))
            val title = when (state) {
                HomeState.READY -> stringResource(if (aaMode) R.string.home_ready_title else R.string.home_media_ready_title)
                HomeState.NEEDS_TAP -> stringResource(R.string.home_needs_tap_title)
                HomeState.CONNECTED -> carName
                HomeState.SEARCHING, HomeState.CONNECTING -> customName ?: searchName ?: stringResource(R.string.nearby_your_car)
                HomeState.NOT_FOUND -> if (connection.wireless == WirelessPhase.FAILED) {
                    stringResource(R.string.home_failed_title, searchName ?: "")
                } else {
                    stringResource(R.string.home_not_found_title)
                }
                HomeState.WIFI_OFF -> stringResource(R.string.home_wifi_off_title)
            }
            val body = when (state) {
                HomeState.READY -> if (aaMode) R.string.home_ready_body else R.string.home_media_ready_body
                HomeState.NEEDS_TAP -> R.string.home_needs_tap_body
                HomeState.CONNECTED -> if (aaMode) R.string.home_connected_body else R.string.home_media_connected_body
                HomeState.SEARCHING -> R.string.home_searching_body
                HomeState.CONNECTING -> R.string.home_connecting_body
                HomeState.NOT_FOUND -> R.string.home_not_found_body
                HomeState.WIFI_OFF -> R.string.home_wifi_off_body
            }
            Text(
                title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Dash.Text,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = Dash.Muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            if (state == HomeState.NEEDS_TAP) {
                Spacer(Modifier.height(20.dp))
                MenuHint(stringResource(R.string.menu_start_server))
            }
            if (state == HomeState.NOT_FOUND) {
                connection.suggestion?.let { found -> Spacer(Modifier.height(18.dp)); SuggestionTile(found.name) { startWireless(context, found.address, found.name) } }
                // Why the hotspot connection didn't come up, and whether the head unit's Wi-Fi needs switching.
                connection.lanVerdict?.let { Spacer(Modifier.height(14.dp)); LanVerdictCard(it, connection.officialAppInstalled) }
            }
            Spacer(Modifier.height(20.dp))
            val cable = carConnected && connection.link == CarLink.CABLE
            StatusCard(
                listOfNotNull(
                    // The Android Auto server only matters in Android Auto mode.
                    if (!aaMode) null else StatusItem(
                        painterResource(R.drawable.ic_server), stringResource(R.string.tile_server),
                        stringResource(if (serverRunning) R.string.status_on else R.string.status_off),
                        if (serverRunning) Lamp.ON else Lamp.ALERT,
                    ),
                    StatusItem(
                        painterResource(if (cable) R.drawable.ic_usb else R.drawable.ic_wifi), stringResource(R.string.tile_link),
                        stringResource(
                            when {
                                cable -> R.string.link_cable_short
                                carConnected -> R.string.link_wireless_short
                                state == HomeState.WIFI_OFF -> R.string.ring_wifi_off
                                else -> R.string.status_waiting
                            },
                        ),
                        when {
                            carConnected -> Lamp.ON
                            state == HomeState.WIFI_OFF -> Lamp.ALERT
                            else -> Lamp.OFF
                        },
                    ),
                    StatusItem(
                        painterResource(R.drawable.ic_car), stringResource(R.string.tile_car),
                        stringResource(if (carConnected) R.string.status_connected else R.string.status_waiting),
                        if (carConnected) Lamp.ON else Lamp.OFF,
                    ),
                ),
            )
            Spacer(Modifier.height(16.dp))
            HomeActions(state, connection, onOpenNearby, aaMode)
            SendLogsLink()
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun RenameCarDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.hero_rename_title)) },
        text = {
            androidx.compose.material3.OutlinedTextField(
                value = text, onValueChange = { text = it.take(40) }, singleLine = true,
                placeholder = { Text(stringResource(R.string.hero_rename_hint)) },
            )
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onSave(text.trim()) }) { Text(stringResource(R.string.hero_rename_save)) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/**
 * Radio + YouTube | Android Auto: two separate ways to use the app. Radio and YouTube on the car need no
 * Android Auto head-unit server, so that mode never asks for it.
 */
@Composable
private fun ModeSwitch(aaMode: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
            .background(Dash.Track, androidx.compose.foundation.shape.RoundedCornerShape(28.dp))
            .padding(4.dp),
    ) {
        for ((aa, label) in listOf(false to R.string.home_mode_media, true to R.string.home_mode_aa)) {
            val on = aa == aaMode
            Box(
                Modifier.weight(1f).height(44.dp)
                    .background(if (on) Dash.Tile else androidx.compose.ui.graphics.Color.Transparent, androidx.compose.foundation.shape.RoundedCornerShape(24.dp))
                    .clickable { onChange(aa) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(label), color = if (on) Dash.Teal else Dash.Muted,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, style = MaterialTheme.typography.titleSmall,
                )
            }
        }
    }
}

/** The main and secondary actions; each state offers its own next step. */
@Composable
private fun HomeActions(state: HomeState, connection: ConnectionSnapshot, onOpenNearby: () -> Unit, aaMode: Boolean) {
    val context = LocalContext.current
    when (state) {
        HomeState.READY -> {
            // One tap: the phone's hotspot and the head unit, nothing else to do (see connectViaHotspot).
            GlowButton(stringResource(R.string.home_connect_hotspot), { connectViaHotspot(context) })
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.home_connect_hotspot_hint), style = MaterialTheme.typography.bodySmall, color = Dash.Muted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Spacer(Modifier.height(8.dp))
            LanTile(R.drawable.ic_wifi, R.string.home_connect_same_wifi, R.string.home_connect_same_wifi_hint) {
                startHotspot(context, AppSettings.LanMode.SAME_WIFI)
            }
            BatteryTile()
            PermissionTiles()
            // Wi-Fi Direct is how Android Auto-only head units connect; not needed for radio and YouTube.
            if (aaMode) DashLink(stringResource(R.string.home_connect_wifi_direct), onOpenNearby)
        }
        HomeState.SEARCHING, HomeState.CONNECTING -> {
            if (connection.lanStep != null) {
                LanChecklist(connection)
                connection.lanVerdict?.let { Spacer(Modifier.height(10.dp)); LanVerdictCard(it, connection.officialAppInstalled) }
                Spacer(Modifier.height(10.dp))
                GlowButton(stringResource(R.string.home_reconnect), { reconnect(context) })
                Spacer(Modifier.height(4.dp))
                DashLink(stringResource(R.string.home_disconnect)) { stopLink(context) }
            } else {
                DashLink(stringResource(R.string.home_use_another_car), onOpenNearby)
            }
        }
        HomeState.CONNECTED -> {
            CarAppsRow()
            PermissionTiles()
            Spacer(Modifier.height(12.dp))
            MirrorControls()
            if (connection.link == CarLink.WIRELESS) {
                // Picture frozen or sound gone: start over without touching the car's Wi-Fi.
                Spacer(Modifier.height(8.dp))
                LanTile(R.drawable.ic_wifi, R.string.home_reconnect, R.string.home_reconnect_hint) { reconnect(context) }
                DashLink(stringResource(R.string.home_disconnect)) { stopLink(context) }
            }
        }
        HomeState.NEEDS_TAP -> AmberButton(stringResource(R.string.open_aa), { AndroidAutoServer.openSettings(context) })
        HomeState.NOT_FOUND -> {
            GlowButton(stringResource(R.string.home_try_again), { retryWireless(context, connection) })
            Spacer(Modifier.height(4.dp))
            DashLink(stringResource(R.string.home_choose_car), onOpenNearby)
        }
        HomeState.WIFI_OFF -> {
            AmberButton(stringResource(R.string.home_wifi_settings), { context.startActivity(Intent(Settings.Panel.ACTION_WIFI)) })
            Spacer(Modifier.height(4.dp))
            DashLink(stringResource(R.string.home_try_again)) { retryWireless(context, connection) }
        }
    }
}

/** Zips the logs and opens the share sheet, so a tester far away can send them over any chat app. */
@Composable
fun SendLogsLink() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Spacer(Modifier.height(4.dp))
    DashLink(stringResource(R.string.home_send_logs)) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { DiagnosticLogger(context, "app").shareAllLogsIntent() } }
                .onSuccess { context.startActivity(Intent.createChooser(it, null)) }
                .onFailure { Toast.makeText(context, it.toString(), Toast.LENGTH_LONG).show() }
        }
    }
}

private fun openCarApp(context: Context, app: String) {
    context.startService(
        Intent(context, UsbLinkForegroundService::class.java)
            .setAction(UsbLinkForegroundService.ACTION_CAR_APP)
            .putExtra(UsbLinkForegroundService.EXTRA_CAR_APP, app),
    )
}

/** YouTube and Radio run by AA Bridge on the car screen, opened from the phone. */
@Composable
private fun CarAppsRow() {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            LanTile(R.drawable.ic_car, R.string.home_car_youtube, R.string.home_car_youtube_hint) {
                openCarApp(context, UsbLinkForegroundService.CAR_APP_YOUTUBE)
            }
        }
        Box(Modifier.weight(1f)) {
            LanTile(R.drawable.ic_car, R.string.home_car_radio, R.string.home_car_radio_hint) {
                openCarApp(context, UsbLinkForegroundService.CAR_APP_RADIO)
            }
        }
    }
}

/** A connect option or car app: icon in a soft disc, a title and one line under it. */
@Composable
private fun LanTile(icon: Int, title: Int, hint: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Dash.Tile)
            .border(1.dp, Dash.TileBorder, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Dash.GlowTeal), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = null, tint = Dash.Teal, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), color = Dash.Text, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(stringResource(hint), color = Dash.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val BASIC_PERMISSIONS = buildList {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) add(android.Manifest.permission.POST_NOTIFICATIONS)
    add(android.Manifest.permission.ACCESS_FINE_LOCATION)
    add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
    add(android.Manifest.permission.RECORD_AUDIO)
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) add(android.Manifest.permission.BLUETOOTH_CONNECT)
}.toTypedArray()

/** Notifications (connection status) and location (night mode, weather) allowed. */
private fun basicsGranted(context: Context): Boolean {
    fun has(p: String) = context.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
    return androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        (has(android.Manifest.permission.ACCESS_COARSE_LOCATION) || has(android.Manifest.permission.ACCESS_FINE_LOCATION))
}

/**
 * What voice search and "now playing" need and don't have yet: the microphone (asked here, on the
 * phone, since the car can't show Android's prompt) and, in the full build, notification access.
 */
@Composable
private fun PermissionTiles() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var micOk by remember { mutableStateOf(true) }
    var nowPlayingOk by remember { mutableStateOf(true) }
    var bluetoothOk by remember { mutableStateOf(true) }
    var hotspotCtlOk by remember { mutableStateOf(true) }
    var basicsOk by remember { mutableStateOf(true) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            basicsOk = basicsGranted(context)
            bluetoothOk = dev.caraalink.wireless.CarBluetooth.hasPermission(context) || !AppSettings.startWithCarBluetooth(context)
            hotspotCtlOk = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R ||
                dev.caraalink.wireless.HotspotControl.canControl(context) || !AppSettings.hotspotFollowsCar(context) ||
                dev.caraalink.wireless.HotspotControl.refused(context)
            micOk = context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            nowPlayingOk = !dev.caraalink.BuildConfig.TOUCH_CONTROL || dev.caraalink.media.PhoneMedia.hasSessionAccess(context)
        }
    }
    val askMic = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> micOk = granted }
    val askBluetooth = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> bluetoothOk = granted }
    // What the old setup wizard asked for, in one tap: notifications, location, microphone, Bluetooth.
    val askBasics = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        basicsOk = basicsGranted(context)
        micOk = context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        bluetoothOk = dev.caraalink.wireless.CarBluetooth.hasPermission(context) || !AppSettings.startWithCarBluetooth(context)
    }
    if (!basicsOk) {
        Spacer(Modifier.height(8.dp))
        LanTile(R.drawable.ic_stat_mf, R.string.home_basics_title, R.string.home_basics_hint) { askBasics.launch(BASIC_PERMISSIONS) }
    }
    // The app turns the hotspot on and restarts it when the head unit is stuck (Android 11+, one permission).
    if (!hotspotCtlOk) {
        Spacer(Modifier.height(8.dp))
        LanTile(R.drawable.car_ic_radio, R.string.home_hotspot_ctl_title, R.string.home_hotspot_ctl_hint) {
            dev.caraalink.wireless.HotspotControl.requestPermission(context)
        }
    }
    // Getting in the car connects by itself: the car's Bluetooth is the signal (Android 12+ asks for it).
    if (!bluetoothOk && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        Spacer(Modifier.height(8.dp))
        LanTile(R.drawable.car_ic_car, R.string.home_bt_title, R.string.home_bt_hint) { askBluetooth.launch(android.Manifest.permission.BLUETOOTH_CONNECT) }
    }
    if (!micOk) {
        Spacer(Modifier.height(8.dp))
        LanTile(R.drawable.car_ic_mic, R.string.home_mic_title, R.string.home_mic_hint) { askMic.launch(android.Manifest.permission.RECORD_AUDIO) }
    }
    if (!nowPlayingOk) {
        Spacer(Modifier.height(8.dp))
        LanTile(R.drawable.car_ic_music, R.string.home_now_playing_title, R.string.home_now_playing_hint) {
            runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
    }
}

/**
 * Hotspot / same Wi-Fi, step by step: is the phone's network up, has the head unit joined it, is it
 * connecting. Each step says what to do when it's the one holding things up.
 */
/**
 * "Why isn't it connected?" in plain words: what the search saw, what to do, and -- the question that keeps
 * coming up -- whether switching the head unit's Wi-Fi off and on is needed.
 */
@Composable
private fun LanVerdictCard(verdict: dev.caraalink.wireless.HotspotVerdict, officialApp: Boolean = false) {
    val context = LocalContext.current
    if (verdict == dev.caraalink.wireless.HotspotVerdict.LOOKING) return
    val (title, todo) = when (verdict) {
        dev.caraalink.wireless.HotspotVerdict.HOTSPOT_OFF -> R.string.lan_verdict_hotspot_off to R.string.lan_verdict_hotspot_off_do
        dev.caraalink.wireless.HotspotVerdict.NOT_ON_HOTSPOT -> R.string.lan_verdict_not_on_hotspot to R.string.lan_verdict_not_on_hotspot_do
        dev.caraalink.wireless.HotspotVerdict.LINK_APP_CLOSED -> R.string.lan_verdict_link_closed to R.string.lan_verdict_link_closed_do
        dev.caraalink.wireless.HotspotVerdict.LINK_SCREEN_CLOSED -> R.string.lan_verdict_screen_closed to R.string.lan_verdict_screen_closed_do
        dev.caraalink.wireless.HotspotVerdict.HEAD_UNIT_BUSY -> R.string.lan_verdict_busy to R.string.lan_verdict_busy_do
        dev.caraalink.wireless.HotspotVerdict.HELLO_IGNORED -> R.string.lan_verdict_ignored to R.string.lan_verdict_ignored_do
        dev.caraalink.wireless.HotspotVerdict.HELLO_IGNORED_LONG -> R.string.lan_verdict_stuck to R.string.lan_verdict_stuck_do
        dev.caraalink.wireless.HotspotVerdict.NO_CONNECT_BACK -> R.string.lan_verdict_no_callback to R.string.lan_verdict_no_callback_do
        dev.caraalink.wireless.HotspotVerdict.DROPPED_EARLY -> R.string.lan_verdict_dropped to R.string.lan_verdict_dropped_do
        dev.caraalink.wireless.HotspotVerdict.LOOKING -> return
    }
    val toggle = when (verdict.toggleWifi) {
        dev.caraalink.wireless.HotspotVerdict.Toggle.NO -> R.string.lan_toggle_no
        dev.caraalink.wireless.HotspotVerdict.Toggle.TRY_FIRST -> R.string.lan_toggle_try
        dev.caraalink.wireless.HotspotVerdict.Toggle.YES -> R.string.lan_toggle_yes
    }
    val toggleColor = if (verdict.toggleWifi == dev.caraalink.wireless.HotspotVerdict.Toggle.YES) Dash.Amber else Dash.Muted
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Dash.Tile)
            .border(1.dp, Dash.TileBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.lan_verdict_heading), color = Dash.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(title), color = Dash.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(todo), color = Dash.Text, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(toggle), color = toggleColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        // The official app on this phone can grab the head unit first ("already connected by another channel").
        val headUnitIgnoring = verdict == dev.caraalink.wireless.HotspotVerdict.HELLO_IGNORED ||
            verdict == dev.caraalink.wireless.HotspotVerdict.HELLO_IGNORED_LONG ||
            verdict == dev.caraalink.wireless.HotspotVerdict.LINK_SCREEN_CLOSED ||
            verdict == dev.caraalink.wireless.HotspotVerdict.HEAD_UNIT_BUSY
        if (officialApp && headUnitIgnoring) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.lan_official_app), color = Dash.Text, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.lan_official_app_stop),
                color = Dash.Teal, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(android.net.Uri.parse("package:" + dev.caraalink.wireless.CarHello.CARBITLINK_PACKAGE))
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun LanChecklist(connection: ConnectionSnapshot) {
    val context = LocalContext.current
    val step = connection.lanStep ?: return
    val sameWifi = AppSettings.lanMode(context) == AppSettings.LanMode.SAME_WIFI
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Dash.Tile)
            .border(1.dp, Dash.TileBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        val networkUp = step != LanStep.NO_NETWORK
        ChecklistRow(
            1, done = networkUp, active = !networkUp,
            title = stringResource(if (sameWifi) R.string.lan_step_wifi else R.string.lan_step_hotspot),
            hint = if (networkUp) null else stringResource(
                when {
                    sameWifi -> R.string.lan_step_wifi_hint
                    // The app switches the hotspot on itself when it may (HotspotControl).
                    dev.caraalink.wireless.HotspotControl.canControl(context) && AppSettings.hotspotFollowsCar(context) -> R.string.lan_step_hotspot_auto
                    else -> R.string.lan_step_hotspot_hint
                },
            ),
            action = if (!networkUp && !sameWifi) stringResource(R.string.lan_open_hotspot) else null,
            onAction = { openHotspotSettings(context) },
        )
        ChecklistRow(
            2, done = step == LanStep.CAR_FOUND,
            active = step == LanStep.WAITING_FOR_CAR || step == LanStep.DEVICE_ON_NETWORK || step == LanStep.CAR_NOT_READY,
            title = stringResource(R.string.lan_step_car),
            hint = when (step) {
                LanStep.WAITING_FOR_CAR -> stringResource(if (sameWifi) R.string.lan_step_car_wifi_hint else R.string.lan_step_car_hint)
                // Something is on the hotspot but not answering: most often the head unit with its phone-link app closed.
                LanStep.DEVICE_ON_NETWORK -> stringResource(R.string.lan_step_device_hint, connection.lanHost ?: "")
                // Found, but its phone-link screen is closed: open EasyConnection on the head unit (no Wi-Fi toggling).
                LanStep.CAR_NOT_READY -> stringResource(R.string.lan_step_car_not_ready, connection.lanHost ?: "")
                else -> connection.lanHost?.let { stringResource(R.string.lan_step_car_found, it) }
            },
        )
        ChecklistRow(
            3, done = false, active = step == LanStep.CAR_FOUND,
            title = stringResource(R.string.lan_step_connect),
            hint = if (step == LanStep.CAR_FOUND) stringResource(R.string.lan_step_connect_hint) else null,
        )
        // Something sits on the hotspot without answering: switching the PHONE's hotspot off and on makes the
        // head unit join again, which wakes its phone-link app -- easier than the head unit's Wi-Fi menu.
        if (step == LanStep.DEVICE_ON_NETWORK && !sameWifi) {
            Spacer(Modifier.height(6.dp))
            androidx.compose.material3.TextButton(onClick = { openHotspotSettings(context) }) {
                Text(stringResource(R.string.lan_restart_hotspot), color = Dash.Teal)
            }
        }
        if (!sameWifi) {
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.lan_tip), color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ChecklistRow(
    number: Int,
    done: Boolean,
    active: Boolean,
    title: String,
    hint: String?,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        val fill = when {
            done -> Dash.Teal
            active -> Dash.Amber
            else -> Dash.Track
        }
        Box(Modifier.size(26.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
            Text(
                if (done) "✓" else number.toString(),
                color = if (done || active) Dash.OnAccent else Dash.Muted,
                fontWeight = FontWeight.Bold, fontSize = 13.sp,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (done || active) Dash.Text else Dash.Muted, style = MaterialTheme.typography.titleSmall)
            if (hint != null) Text(hint, color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
            if (action != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    action,
                    color = Dash.Teal,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Dash.GlowTeal).clickable(onClick = onAction)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/**
 * Battery optimisation lets Android freeze the app with the screen off, which is the usual reason a
 * wireless connection drops after a few minutes. Offered until the owner allows it.
 */
@Composable
private fun BatteryTile() {
    val context = LocalContext.current
    val pm = context.getSystemService(android.os.PowerManager::class.java)
    var exempt by remember { mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            exempt = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        }
    }
    if (exempt) return
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Dash.GlowAmber)
            .clickable {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:${context.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.home_battery_title), color = Dash.Text, style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.home_battery_hint), color = Dash.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** A device with the remembered car's name, one tap away. */
@Composable
private fun SuggestionTile(name: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Dash.Tile)
            .border(1.dp, Dash.Teal.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_car), contentDescription = null, tint = Dash.Teal)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.home_found_nearby, name), color = Dash.Text, style = MaterialTheme.typography.bodyLarge)
    }
}
