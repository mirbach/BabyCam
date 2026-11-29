package com.babycam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.service.ViewerService
import com.babycam.service.ViewerService.Status
import kotlin.math.sqrt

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
