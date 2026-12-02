package com.babycam.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.motion.MotionPrefs
import com.babycam.pairing.PairingStore
import com.babycam.pairing.QrCode
import com.babycam.service.CameraStreamService
import com.babycam.service.Notifications
import com.babycam.service.VpnWatcher
import kotlinx.coroutines.delay

@Composable
fun CameraScreen(onBack: () -> Unit, onSettings: () -> Unit) {
    val st by CameraStreamService.state.collectAsStateWithLifecycle()
    val c = MaterialTheme.colorScheme
    Scaffold(
        containerColor = c.background,
        topBar = {
            BabyTopBar(stringResource(R.string.role_camera), onBack) {
                when {
                    st.error != null -> StatusPill(stringResource(R.string.error), dot = c.error)
                    st.running && st.viewers.isNotEmpty() -> StatusPill(stringResource(R.string.pill_on_air), dot = c.primary)
                    st.running -> StatusPill(stringResource(R.string.pill_ready), dot = c.onSurfaceVariant)
                }
            }
        },
    ) { pad ->
        Box(Modifier.scaffoldBody(pad)) {
            PermissionGate(
                listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
                stringResource(R.string.camera_permission_rationale),
            ) {
                CameraContent(onStopped = onBack, onSettings = onSettings)
            }
        }
    }
}

@Composable
private fun CameraContent(onStopped: () -> Unit, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val st by CameraStreamService.state.collectAsStateWithLifecycle()
    var dimmed by rememberSaveable { mutableStateOf(false) }
    var showQr by rememberSaveable { mutableStateOf(CameraPrefs.showQr(ctx) ?: PairingStore.viewers.value.isEmpty()) }

    LaunchedEffect(Unit) {
        if (!CameraStreamService.state.value.running) CameraStreamService.start(ctx)
    }

    val onShowQr: (Boolean) -> Unit = { showQr = it; CameraPrefs.setShowQr(ctx, it) }
    val onStop: () -> Unit = {
        CameraStreamService.stop(ctx)
        onStopped()
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) {
            // On its side: the preview takes the full height on the start side, everything else
            // scrolls in a pane next to it. The pane gets what a 16:9 preview leaves over, within limits.
            val gap = 18.dp
            val previewWidth = (maxHeight - 16.dp) * 16f / 9f
            val pane = (maxWidth - previewWidth - gap * 3).coerceIn(300.dp, maxOf(300.dp, maxWidth * 0.5f))
            Row(
                Modifier.fillMaxSize().padding(start = gap, end = gap, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    CameraPreview(st, Modifier.aspectRatio(16f / 9f))
                }
                Column(
                    Modifier.width(pane).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    StatusLine(st)
                    WifiPill()
                    VpnWarning()
                    CameraButtons(st, onDim = { dimmed = true })
                    CameraDetails(st, showQr, onShowQr, onSettings, onStop)
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp).padding(bottom = 16.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                StatusLine(st)
                WifiPill()
                VpnWarning()
                if (st.running && CameraStreamService.streamer != null) {
                    CameraPreview(st, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    CameraButtons(st, onDim = { dimmed = true })
                }
                CameraDetails(st, showQr, onShowQr, onSettings, onStop)
            }
        }

        if (dimmed) DimOverlay(onWake = { dimmed = false })
    }

    st.approval?.let { ApprovalDialog(it) }
}

/** What the camera sees. Until the camera is running it is a dark box with a spinner. */
@Composable
private fun CameraPreview(st: CameraStreamService.State, modifier: Modifier) {
    val streamer = CameraStreamService.streamer
    Box(modifier.clip(MaterialTheme.shapes.large).background(Nightlight.Video)) {
        if (st.running && streamer != null) {
            RtcVideo(
                modifier = Modifier.fillMaxSize(),
                key = streamer,
                attach = { streamer.videoTrack.addSink(it) },
                detach = { streamer.videoTrack.removeSink(it) },
            )
            Text(
                stringResource(R.string.camera_preview),
                style = MaterialTheme.typography.labelMedium,
                color = Nightlight.Ink,
                modifier = Modifier.align(Alignment.BottomStart).padding(12.dp)
                    .background(Nightlight.GlassLight, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
            )
        } else if (st.error == null) {
            CircularProgressIndicator(color = Nightlight.Amber, trackColor = Nightlight.Card, modifier = Modifier.align(Alignment.Center))
        }
    }
}

/** Switch between front and back camera, and dim the screen while streaming. */
@Composable
private fun CameraButtons(st: CameraStreamService.State, onDim: () -> Unit) {
    val streamer = CameraStreamService.streamer
    if (!st.running || streamer == null) return
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SoftButton(stringResource(R.string.camera_switch), { streamer.switchCamera() }, Modifier.weight(1f))
        SoftButton(stringResource(R.string.camera_dim), onDim, Modifier.weight(1f))
    }
}

@Composable
private fun VpnWarning() {
    val c = MaterialTheme.colorScheme
    val vpn by VpnWatcher.active.collectAsStateWithLifecycle()
    if (!vpn) return
    Text(
        stringResource(R.string.camera_vpn_warning),
        style = MaterialTheme.typography.bodyMedium,
        color = c.error,
        modifier = Modifier.fillMaxWidth()
            .background(c.errorContainer.copy(alpha = 0.35f), MaterialTheme.shapes.large).padding(14.dp),
    )
}

/** Everything below the preview: motion, pairing, paired phones and the stop button. */
@Composable
private fun CameraDetails(
    st: CameraStreamService.State,
    showQr: Boolean,
    onShowQr: (Boolean) -> Unit,
    onSettings: () -> Unit,
    onStop: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val pairedViewers by PairingStore.viewers.collectAsStateWithLifecycle()

    MotionCard(st, onSettings)

    NotificationsOffHint()

    if (st.running) PairCard(st, showQr, onShowQr)

    if (pairedViewers.isNotEmpty()) {
        Column(
            Modifier.fillMaxWidth().background(c.surfaceContainerLow, MaterialTheme.shapes.large)
                .padding(start = 18.dp, end = 6.dp, top = 14.dp, bottom = 6.dp),
        ) {
            Text(stringResource(R.string.paired_viewers), style = MaterialTheme.typography.labelLarge, color = c.onSurfaceVariant)
            pairedViewers.forEach { v ->
                val watching = st.viewers.contains(v.name)
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(v.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(if (watching) R.string.watching_now else R.string.not_connected),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (watching) c.primary else c.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = {
                        PairingStore.removeViewer(v.id)
                        CameraStreamService.disconnectViewer(v.id)
                    }) { Icon(Icons.Filled.Delete, stringResource(R.string.unpair_named, v.name), tint = c.onSurfaceVariant) }
                }
            }
        }
    }

    BatteryOptimizationHint()

    BigButton(stringResource(R.string.camera_stop), danger = true, onClick = onStop)
    Text(
        stringResource(R.string.camera_background_hint),
        style = MaterialTheme.typography.bodySmall,
        color = c.onSurfaceVariant,
    )
}

/** Whether this camera watches for movement or records, with a way to the settings. */
@Composable
private fun MotionCard(st: CameraStreamService.State, onSettings: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val cfg by MotionPrefs.config.collectAsStateWithLifecycle()
    Row(
        Modifier.fillMaxWidth().background(c.surfaceContainerLow, MaterialTheme.shapes.large)
            .padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(10.dp).background(if (st.moving) c.primary else c.onSurfaceVariant, CircleShape))
        Text(
            stringResource(
                when {
                    !cfg.det -> R.string.camera_motion_off
                    st.moving && cfg.recording -> R.string.camera_motion_recording
                    st.moving -> R.string.camera_motion_now
                    cfg.recording -> R.string.camera_motion_watching_recording
                    else -> R.string.camera_motion_watching
                }
            ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        LineButton(stringResource(R.string.settings_title), onSettings)
    }
}

/** A phone scanned the code: the person at the camera decides whether it may watch. */
@Composable
private fun ApprovalDialog(a: CameraStreamService.Approval) {
    val c = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        containerColor = c.surfaceContainerHigh,
        title = { Text(stringResource(R.string.approve_title, a.viewerName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.approve_text))
                Text(
                    a.code,
                    style = MaterialTheme.typography.displayMedium.copy(textDirection = TextDirection.Ltr),
                    color = c.primary,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { CameraStreamService.answerPairing(a.key, allow = true) }) {
                Text(stringResource(R.string.approve_allow))
            }
        },
        dismissButton = {
            TextButton(onClick = { CameraStreamService.answerPairing(a.key, allow = false) }) {
                Text(stringResource(R.string.approve_deny), color = c.error)
            }
        },
    )
}

/** Without notifications nobody near the phone can see that the camera is on, so say so. */
@Composable
private fun NotificationsOffHint() {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    var on by remember { mutableStateOf(Notifications.cameraNotificationsOn(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { on = Notifications.cameraNotificationsOn(ctx) }
    if (on) return
    Column(
        Modifier.fillMaxWidth().background(c.errorContainer.copy(alpha = 0.35f), MaterialTheme.shapes.large).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.camera_notifications_off), style = MaterialTheme.typography.bodyMedium, color = c.error)
        LineButton(
            stringResource(R.string.camera_notifications_settings),
            onClick = {
                ctx.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * The pairing code. It only works while it is on screen, for [CameraStreamService.PAIRING_WINDOW_MS]
 * at most, and is replaced after every pairing, so a code seen or photographed once is useless later.
 */
@Composable
private fun PairCard(st: CameraStreamService.State, showQr: Boolean, onShowQr: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    val payload = st.payload
    // Bumped by "Show a new code" to open pairing again after it expired or was used.
    var generation by rememberSaveable { mutableIntStateOf(0) }
    LifecycleResumeEffect(showQr, generation) {
        if (showQr) CameraStreamService.openPairing()
        onPauseOrDispose { CameraStreamService.closePairing() }
    }
    Column(
        Modifier.fillMaxWidth().background(c.surfaceContainerHigh, MaterialTheme.shapes.large).padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.pair_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth())
        when {
            !showQr -> LineButton(stringResource(R.string.pair_show_code), { onShowQr(true) }, Modifier.fillMaxWidth())
            !st.pairingOpen -> {
                Text(
                    stringResource(R.string.pair_code_expired),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                LineButton(stringResource(R.string.pair_new_code), { generation++ }, Modifier.fillMaxWidth())
                LineButton(stringResource(R.string.pair_hide_code), { onShowQr(false) })
            }
            payload == null -> Text(
                stringResource(R.string.pair_no_wifi),
                style = MaterialTheme.typography.bodyMedium,
                color = c.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            else -> {
                SecureWindow()
                val text = payload.encode()
                val qr = remember(text) { QrCode.render(text) }
                Box(Modifier.background(Color.White, RoundedCornerShape(24.dp)).padding(14.dp)) {
                    Image(qr, contentDescription = stringResource(R.string.pair_qr_description), modifier = Modifier.size(220.dp))
                }
                Text(
                    stringResource(R.string.pair_instructions),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                val left by produceState(remainingSeconds(st.pairingUntil), st.pairingUntil) {
                    while (true) {
                        value = remainingSeconds(st.pairingUntil)
                        delay(1000)
                    }
                }
                Text(
                    stringResource(R.string.pair_code_valid_for, "%d:%02d".format(left / 60, left % 60)),
                    style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Ltr),
                    color = c.onSurfaceVariant,
                )
                Text(
                    "${payload.ip} · ${payload.port}",
                    // An address reads left to right in every language.
                    style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Ltr),
                    color = c.onSurfaceVariant,
                )
                LineButton(stringResource(R.string.pair_hide_code), { onShowQr(false) })
            }
        }
    }
}

private fun remainingSeconds(until: Long): Long =
    ((until - SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(0)

@Composable
private fun StatusLine(st: CameraStreamService.State) {
    val c = MaterialTheme.colorScheme
    val (text, dot) = when {
        st.error != null -> st.error to c.error
        !st.running -> stringResource(R.string.camera_starting) to c.onSurfaceVariant
        st.problem != null -> st.problem to c.error
        st.viewers.isEmpty() -> stringResource(R.string.camera_waiting) to c.onSurfaceVariant
        else -> stringResource(R.string.camera_streaming_to, st.viewers.joinToString()) to c.primary
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(10.dp).background(dot, CircleShape))
        Text(text, style = MaterialTheme.typography.titleMedium, color = if (st.error != null || st.problem != null) c.error else c.onSurface)
    }
}

/** Black, almost-off screen while still streaming; tap to wake. */
@Composable
private fun DimOverlay(onWake: () -> Unit) {
    val activity = LocalActivity.current
    DisposableEffect(Unit) {
        val w = activity?.window
        w?.let {
            it.attributes = it.attributes.apply { screenBrightness = 0.01f }
            it.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            w?.let {
                it.attributes = it.attributes.apply {
                    screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                it.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClick = onWake)) {
        Text(stringResource(R.string.camera_dim_wake), color = Color(0xFF2B2550), modifier = Modifier.align(Alignment.Center))
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun BatteryOptimizationHint() {
    val ctx = LocalContext.current
    val pm = remember { ctx.getSystemService(PowerManager::class.java) }
    var ignoring by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ignoring = pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }
    if (ignoring) return
    LineButton(
        stringResource(R.string.camera_allow_unrestricted),
        onClick = {
            ctx.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
            )
        },
        modifier = Modifier.fillMaxWidth(),
    )
}
