package com.babycam.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.service.ViewerService
import com.babycam.service.VpnWatcher
import com.babycam.service.ViewerService.Status
import kotlin.math.sqrt

/** At or below this level (and not charging) the camera battery turns coral. */
private const val LOW_BATTERY = 20

/** Relative heights of the sound meter bars, low at the edges like a soft waveform. */
private val MeterShape = listOf(
    8, 14, 10, 22, 30, 18, 12, 26, 36, 24, 14, 10, 18, 28, 34, 20, 12, 8, 16, 24, 14, 10, 8, 12, 18, 10, 8, 6,
)

/**
 * Full-screen live view. Always drawn in the Nightlight palette, since it sits over
 * video and is mostly used in a dark room.
 */
@Composable
fun WatchScreen(onClose: () -> Unit) {
    val st by ViewerService.state.collectAsStateWithLifecycle()
    val vpn by VpnWatcher.active.collectAsStateWithLifecycle()
    BackHandler(onBack = onClose)
    val streaming = st.status == Status.STREAMING

    Box(Modifier.fillMaxSize().background(Nightlight.Video)) {
        RtcVideo(
            modifier = Modifier.fillMaxSize(),
            key = Unit,
            attach = { ViewerService.videoSink.setTarget(it) },
            detach = { ViewerService.videoSink.setTarget(null) },
            keepScreenOn = true,
        )

        if (!streaming) {
            Column(
                Modifier.align(Alignment.Center).padding(32.dp)
                    .background(Nightlight.Glass, RoundedCornerShape(28.dp)).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (st.status != Status.ERROR) CircularProgressIndicator(color = Nightlight.Amber, trackColor = Nightlight.Card)
                Text(
                    statusText(st),
                    color = Nightlight.Ink,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                if (st.status == Status.ERROR) {
                    Button(
                        onClick = onClose,
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Nightlight.Amber, contentColor = Nightlight.OnAmber),
                    ) { Text("Back", style = MaterialTheme.typography.titleMedium) }
                }
            }
        }

        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val name = st.cameraName ?: "Camera"
            StatusPill(
                if (streaming) "$name · Live" else name,
                dot = if (streaming) Nightlight.Amber else Nightlight.Muted,
                container = Nightlight.GlassLight,
                content = Nightlight.Ink,
            )
            Spacer(Modifier.weight(1f))
            st.cameraBattery?.let { BatteryPill(level = it, charging = st.cameraCharging) }
        }

        // Connected but something is wrong on the camera side: say so over the picture.
        val warning = when {
            !streaming -> null
            st.cameraProblem != null -> st.cameraProblem
            st.videoStalled -> "The picture has frozen. Check the camera phone."
            else -> null
        }
        if (warning != null) {
            Text(
                warning,
                color = Nightlight.OnCoral,
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(32.dp)
                    .background(Nightlight.Coral, RoundedCornerShape(20.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
            )
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(12.dp)
                .background(Nightlight.Glass, RoundedCornerShape(32.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SoundMeter(level = if (st.muted) 0f else sqrt(st.audioLevel.coerceIn(0f, 1f)))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(
                    onClick = { ViewerService.setMuted(!st.muted) },
                    modifier = Modifier.size(64.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (st.muted) Nightlight.Amber else Nightlight.Card,
                        contentColor = if (st.muted) Nightlight.OnAmber else Nightlight.Ink,
                    ),
                ) {
                    Icon(
                        painterResource(if (st.muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up),
                        contentDescription = if (st.muted) "Unmute" else "Mute",
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = onClose,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Nightlight.Coral, contentColor = Nightlight.OnCoral),
                    modifier = Modifier.height(64.dp),
                ) { Text("Stop watching", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 12.dp)) }
            }
            if (vpn) {
                Text(
                    "VPN on – if the picture drops, turn it off or allow local network access.",
                    color = Nightlight.Amber,
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            BatteryHint()
            Text(
                if (st.muted) "Sound is muted." else "Lock the phone to keep listening.",
                color = Nightlight.Muted,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Camera phone battery: a small battery glyph filled to the level, plus the percentage. */
@Composable
private fun BatteryPill(level: Int, charging: Boolean) {
    val low = level <= LOW_BATTERY && !charging
    val accent = if (low) Nightlight.Coral else Nightlight.Amber
    val spoken = "Camera battery $level percent" + when {
        charging -> ", charging"
        low -> ", low"
        else -> ""
    }
    Row(
        Modifier.background(Nightlight.GlassLight, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp)
            .clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BatteryGlyph(level = level, fill = accent)
        if (charging) {
            Icon(painterResource(R.drawable.ic_bolt), contentDescription = null, tint = Nightlight.Amber, modifier = Modifier.size(14.dp))
        }
        Text("$level%", color = if (low) Nightlight.Coral else Nightlight.Ink, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun BatteryGlyph(level: Int, fill: Color) {
    Canvas(Modifier.size(width = 24.dp, height = 12.dp)) {
        val stroke = 1.5.dp.toPx()
        val nub = 2.dp.toPx()
        val bodyW = size.width - nub - 1.dp.toPx()
        drawRoundRect(
            color = Nightlight.Muted,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(bodyW - stroke, size.height - stroke),
            cornerRadius = CornerRadius(3.dp.toPx()),
            style = Stroke(stroke),
        )
        drawRoundRect(
            color = Nightlight.Muted,
            topLeft = Offset(size.width - nub, size.height * 0.3f),
            size = Size(nub, size.height * 0.4f),
            cornerRadius = CornerRadius(1.dp.toPx()),
        )
        val inset = stroke + 1.dp.toPx()
        val inner = bodyW - inset * 2
        val w = (inner * level.coerceIn(0, 100) / 100f).coerceAtLeast(if (level > 0) 1.5.dp.toPx() else 0f)
        if (w > 0f) {
            drawRoundRect(
                color = fill,
                topLeft = Offset(inset, inset),
                size = Size(w, size.height - inset * 2),
                cornerRadius = CornerRadius(1.5.dp.toPx()),
            )
        }
    }
}

/**
 * Battery optimisation can stop the viewer overnight on many phones, just like the camera,
 * so offer the same "run unrestricted" shortcut here until it is granted.
 */
@SuppressLint("BatteryLife")
@Composable
private fun BatteryHint() {
    val ctx = LocalContext.current
    val pm = remember { ctx.getSystemService(PowerManager::class.java) }
    var ignoring by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ignoring = pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }
    if (ignoring) return
    Text(
        "Allow running unrestricted, so the phone does not stop listening overnight",
        color = Nightlight.Amber,
        style = MaterialTheme.typography.labelLarge,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
            .clickable {
                ctx.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                )
            }
            .padding(vertical = 6.dp),
    )
}

/** Bar meter: bars light up in amber from the left as the sound level rises. */
@Composable
private fun SoundMeter(level: Float) {
    val lit = (level * MeterShape.size).toInt()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Sound", color = Nightlight.Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(48.dp))
        Row(
            Modifier.weight(1f).height(40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            MeterShape.forEachIndexed { i, h ->
                Box(
                    Modifier.weight(1f).height(h.dp)
                        .background(if (i < lit) Nightlight.Amber else Nightlight.Line, RoundedCornerShape(3.dp))
                )
            }
        }
    }
}

private fun statusText(st: ViewerService.State): String = when (st.status) {
    Status.IDLE -> "Not connected"
    Status.CONNECTING -> "Connecting to camera…"
    Status.SEARCHING -> st.message ?: "Looking for the camera…"
    Status.AUTHENTICATING -> "Verifying camera…"
    Status.NEGOTIATING -> "Starting video…"
    Status.STREAMING -> ""
    Status.RECONNECTING -> st.message ?: "Reconnecting…"
    Status.ERROR -> st.message ?: "Error"
}
