package com.babycam.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.net.LanUtils
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

/** What the phone can say about the Wi-Fi it is on. */
sealed interface WifiState {
    data object Checking : WifiState
    data class Named(val ssid: String) : WifiState
    /** On Wi-Fi, but Android only reveals the name to apps with (precise) location access. */
    data object NeedsPermission : WifiState
    /** Permission is there, but Android hides the name while location is switched off. */
    data object LocationOff : WifiState
    /** On Wi-Fi, name not available for another reason. */
    data object Unnamed : WifiState
    /** No Wi-Fi, but a local address: usually this phone is the hotspot, or on a cable. */
    data object OtherLan : WifiState
    data object None : WifiState
}

private data class WifiReading(val onWifi: Boolean, val ssid: String?, val otherLan: Boolean)

/**
 * Follows the phone's Wi-Fi networks (with or without internet) and their names. The name is only
 * filled in when the app may see it, and the callback has to be registered again once it may.
 */
private fun wifiReadings(ctx: Context): Flow<WifiReading> = callbackFlow {
    val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java)
    val ssids = LinkedHashMap<Network, String?>()

    fun publish() {
        val reading = synchronized(ssids) {
            WifiReading(
                onWifi = ssids.isNotEmpty(),
                ssid = ssids.values.lastOrNull { it != null },
                otherLan = ssids.isEmpty() && LanUtils.lanIpv4() != null,
            )
        }
        trySend(reading)
    }

    val callback = object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            synchronized(ssids) { ssids[network] = ssidOf(caps) }
            publish()
        }

        override fun onLost(network: Network) {
            synchronized(ssids) { ssids.remove(network) }
            publish()
        }
    }
    val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        // A Wi-Fi without internet still connects the two phones.
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()
    val registered = runCatching { cm.registerNetworkCallback(request, callback) }.isSuccess
    // With no Wi-Fi at all the callback never fires, so report "no Wi-Fi" after a moment.
    launch {
        delay(800)
        if (synchronized(ssids) { ssids.isEmpty() }) publish()
    }
    awaitClose { if (registered) runCatching { cm.unregisterNetworkCallback(callback) } }
}

private fun ssidOf(caps: NetworkCapabilities): String? {
    val raw = (caps.transportInfo as? WifiInfo)?.ssid ?: return null
    if (raw == WifiManager.UNKNOWN_SSID) return null
    return raw.removeSurrounding("\"").ifBlank { null }
}

private fun hasPreciseLocation(ctx: Context) =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun isLocationOn(ctx: Context) =
    runCatching { ctx.getSystemService(LocationManager::class.java).isLocationEnabled }.getOrDefault(true)

@Composable
fun rememberWifiState(): WifiState {
    val ctx = LocalContext.current
    var permitted by remember { mutableStateOf(hasPreciseLocation(ctx)) }
    var locationOn by remember { mutableStateOf(isLocationOn(ctx)) }
    // Coming back from the permission dialog or from Settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permitted = hasPreciseLocation(ctx)
        locationOn = isLocationOn(ctx)
    }
    val flow = remember(permitted, locationOn) { wifiReadings(ctx) }
    val reading by flow.collectAsStateWithLifecycle(initialValue = null)
    val r = reading ?: return WifiState.Checking
    return when {
        !r.onWifi -> if (r.otherLan) WifiState.OtherLan else WifiState.None
        r.ssid != null -> WifiState.Named(r.ssid)
        !permitted -> WifiState.NeedsPermission
        !locationOn -> WifiState.LocationOff
        else -> WifiState.Unnamed
    }
}

/**
 * Small pill with the name of the Wi-Fi this phone is on, so both phones can be checked at a glance.
 * When Android hides the name, tapping it explains why and asks for the permission it needs.
 */
@Composable
fun WifiPill(
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurface,
    muted: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    val state = rememberWifiState()
    if (state == WifiState.Checking) return
    var explain by remember { mutableStateOf(false) }

    val text = when (state) {
        is WifiState.Named -> state.ssid
        WifiState.NeedsPermission, WifiState.Unnamed -> stringResource(R.string.wifi_name_hidden)
        WifiState.LocationOff -> stringResource(R.string.wifi_location_off)
        WifiState.OtherLan -> stringResource(R.string.wifi_other_lan)
        else -> stringResource(R.string.wifi_none)
    }
    val spoken = if (state is WifiState.Named) stringResource(R.string.wifi_connected_to, state.ssid) else text
    val actionable = state == WifiState.NeedsPermission || state == WifiState.LocationOff
    val named = state is WifiState.Named

    Row(
        modifier
            .background(container, CircleShape)
            .then(if (actionable) Modifier.clickable(role = Role.Button) { explain = true } else Modifier)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_wifi), contentDescription = null,
            tint = if (named) accent else muted, modifier = Modifier.size(16.dp),
        )
        Text(
            text,
            color = if (named) content else muted,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (state == WifiState.NeedsPermission) {
            Text(stringResource(R.string.wifi_show), color = accent, style = MaterialTheme.typography.labelLarge)
        }
    }

    if (explain) WifiNameDialog(locationOff = state == WifiState.LocationOff, onDone = { explain = false })
}

@Composable
private fun WifiNameDialog(locationOff: Boolean, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    var askedAt by remember { mutableLongStateOf(0L) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Answered at once means Android did not even show its dialog (denied for good): go to Settings.
        val instant = SystemClock.elapsedRealtime() - askedAt < 400
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] != true && instant) {
            ctx.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        onDone()
    }
    AlertDialog(
        onDismissRequest = onDone,
        containerColor = c.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
        icon = { Icon(painterResource(R.drawable.ic_wifi), null, tint = c.primary) },
        title = {
            Text(stringResource(if (locationOff) R.string.wifi_dialog_location_off_title else R.string.wifi_dialog_title))
        },
        text = {
            Text(
                stringResource(if (locationOff) R.string.wifi_dialog_location_off_text else R.string.wifi_dialog_text),
                color = c.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(onClick = {
                if (locationOff) {
                    runCatching {
                        ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    onDone()
                } else {
                    askedAt = SystemClock.elapsedRealtime()
                    // Android 12+ only grants precise location together with the approximate one.
                    launcher.launch(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    )
                }
            }) {
                Text(stringResource(if (locationOff) R.string.wifi_dialog_open_settings else R.string.wifi_dialog_allow))
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.wifi_dialog_not_now)) } },
    )
}
