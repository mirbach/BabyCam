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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.pairing.PairingStore
import com.babycam.pairing.QrCode
import com.babycam.service.CameraStreamService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Camera") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        }
    ) { pad ->
        Box(Modifier.padding(pad)) {
            PermissionGate(
                listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
                "BabyCam needs the camera and microphone to stream video and sound to your viewer phone.",
            ) {
                CameraContent(onStopped = onBack)
            }
        }
    }
}

@Composable
private fun CameraContent(onStopped: () -> Unit) {
    val ctx = LocalContext.current
    val st by CameraStreamService.state.collectAsStateWithLifecycle()
    val pairedViewers by PairingStore.viewers.collectAsStateWithLifecycle()
    var dimmed by rememberSaveable { mutableStateOf(false) }
    var showQr by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        if (!CameraStreamService.state.value.running) CameraStreamService.start(ctx)
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            StatusCard(st)

            val streamer = CameraStreamService.streamer
            if (st.running && streamer != null) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
                    RtcVideo(
                        modifier = Modifier.fillMaxSize(),
                        key = streamer,
                        attach = { streamer.videoTrack.addSink(it) },
                        detach = { streamer.videoTrack.removeSink(it) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { streamer.switchCamera() }) { Text("Switch camera") }
                    FilledTonalButton(onClick = { dimmed = true }) { Text("Dim screen") }
                }
            }

            if (st.running) {
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Pair a viewer", style = MaterialTheme.typography.titleMedium)
                        val payload = st.payload
                        when {
                            payload == null -> Text("Not connected to Wi-Fi. Join the same network as the viewer phone.")
                            showQr -> {
                                val text = payload.encode()
                                val qr = remember(text) { QrCode.render(text) }
                                Image(qr, contentDescription = "Pairing QR code", modifier = Modifier.size(260.dp))
                                Text(
                                    "On the other phone open Viewer → Pair camera and scan this code.",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text("${payload.ip}:${payload.port}", style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(onClick = { showQr = false }) { Text("Hide code") }
                            }
                            else -> OutlinedButton(onClick = { showQr = true }) { Text("Show pairing code") }
                        }
                    }
                }
            }

            if (pairedViewers.isNotEmpty()) {
                Text("Paired viewers", style = MaterialTheme.typography.titleMedium)
                pairedViewers.forEach { v ->
                    ListItem(
                        headlineContent = { Text(v.name) },
                        supportingContent = { Text(if (st.viewers.contains(v.name)) "Watching now" else "Not connected") },
                        trailingContent = {
                            IconButton(onClick = {
                                PairingStore.removeViewer(v.id)
                                CameraStreamService.disconnectViewer(v.id)
                            }) { Icon(Icons.Filled.Delete, "Unpair ${v.name}") }
                        },
                    )
                }
            }

            BatteryOptimizationHint()

            Button(
                onClick = {
                    CameraStreamService.stop(ctx)
                    onStopped()
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Stop camera") }
            Text(
                "You can lock this phone: streaming continues in the background until you press Stop " +
                    "(also available in the notification). Keep it plugged in for long sessions.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        if (dimmed) DimOverlay(onWake = { dimmed = false })
    }
}

@Composable
private fun StatusCard(st: CameraStreamService.State) {
    val (text, color) = when {
        st.error != null -> st.error to MaterialTheme.colorScheme.error
        !st.running -> "Starting camera…" to MaterialTheme.colorScheme.onSurface
        st.viewers.isEmpty() -> "Camera on – waiting for a viewer" to MaterialTheme.colorScheme.onSurface
        else -> "Streaming to: ${st.viewers.joinToString()}" to MaterialTheme.colorScheme.primary
    }
    Text(text, color = color, style = MaterialTheme.typography.titleMedium)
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
        Text("Streaming – tap to wake", color = Color(0xFF333333), modifier = Modifier.align(Alignment.Center))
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
    OutlinedButton(
        onClick = {
            ctx.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
            )
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Allow running unrestricted (recommended)") }
}
