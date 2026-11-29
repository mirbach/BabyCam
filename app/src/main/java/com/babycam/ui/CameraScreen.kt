package com.babycam.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.pairing.PairingStore
import com.babycam.pairing.QrCode
import com.babycam.service.CameraStreamService
import com.babycam.service.VpnWatcher

@Composable
fun CameraScreen(onBack: () -> Unit) {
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
        Box(Modifier.padding(pad)) {
            PermissionGate(
                listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
                stringResource(R.string.camera_permission_rationale),
            ) {
                CameraContent(onStopped = onBack)
            }
        }
    }
}

@Composable
private fun CameraContent(onStopped: () -> Unit) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    val st by CameraStreamService.state.collectAsStateWithLifecycle()
    val pairedViewers by PairingStore.viewers.collectAsStateWithLifecycle()
    var dimmed by rememberSaveable { mutableStateOf(false) }
    var showQr by rememberSaveable { mutableStateOf(CameraPrefs.showQr(ctx)) }

    LaunchedEffect(Unit) {
        if (!CameraStreamService.state.value.running) CameraStreamService.start(ctx)
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp).padding(bottom = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            StatusLine(st)
            WifiPill()

            val vpn by VpnWatcher.active.collectAsStateWithLifecycle()
            if (vpn) {
                Text(
                    stringResource(R.string.camera_vpn_warning),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.error,
                    modifier = Modifier.fillMaxWidth()
                        .background(c.errorContainer.copy(alpha = 0.35f), MaterialTheme.shapes.large).padding(14.dp),
                )
            }

            val streamer = CameraStreamService.streamer
            if (st.running && streamer != null) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        .clip(MaterialTheme.shapes.large).background(Nightlight.Video)
                ) {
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
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftButton(stringResource(R.string.camera_switch), { streamer.switchCamera() }, Modifier.weight(1f))
                    SoftButton(stringResource(R.string.camera_dim), { dimmed = true }, Modifier.weight(1f))
                }
            }

            if (st.running) PairCard(st, showQr, onShowQr = { showQr = it; CameraPrefs.setShowQr(ctx, it) })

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

            BigButton(stringResource(R.string.camera_stop), danger = true, onClick = {
                CameraStreamService.stop(ctx)
                onStopped()
            })
            Text(
                stringResource(R.string.camera_background_hint),
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
        }

        if (dimmed) DimOverlay(onWake = { dimmed = false })
    }
}

@Composable
private fun PairCard(st: CameraStreamService.State, showQr: Boolean, onShowQr: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    val payload = st.payload
    Column(
        Modifier.fillMaxWidth().background(c.surfaceContainerHigh, MaterialTheme.shapes.large).padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.pair_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth())
        when {
            payload == null -> Text(
                stringResource(R.string.pair_no_wifi),
                style = MaterialTheme.typography.bodyMedium,
                color = c.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            showQr -> {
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
                Text(
                    "${payload.ip} · ${payload.port}",
                    // An address reads left to right in every language.
                    style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Ltr),
                    color = c.onSurfaceVariant,
                )
                LineButton(stringResource(R.string.pair_hide_code), { onShowQr(false) })
            }
            else -> LineButton(stringResource(R.string.pair_show_code), { onShowQr(true) }, Modifier.fillMaxWidth())
        }
    }
}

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
