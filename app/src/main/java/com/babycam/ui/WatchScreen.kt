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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.service.ViewerService
import com.babycam.service.ViewerService.Status
import kotlin.math.sqrt

@Composable
fun WatchScreen(onClose: () -> Unit) {
    val st by ViewerService.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onClose)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        RtcVideo(
            modifier = Modifier.fillMaxSize(),
            key = Unit,
            attach = { ViewerService.videoSink.setTarget(it) },
            detach = { ViewerService.videoSink.setTarget(null) },
            keepScreenOn = true,
        )

        if (st.status != Status.STREAMING) {
            Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (st.status != Status.ERROR) CircularProgressIndicator()
                Text(statusText(st), color = Color.White, textAlign = TextAlign.Center)
                if (st.status == Status.ERROR) Button(onClick = onClose) { Text("Back") }
            }
        }

        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.size(10.dp).background(
                    if (st.status == Status.STREAMING) Color(0xFF4CAF50) else Color(0xFFFFA000), CircleShape
                )
            )
            Text(st.cameraName ?: "Camera", color = Color.White, style = MaterialTheme.typography.titleMedium)
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                .background(Color(0x66000000)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val level = sqrt(st.audioLevel.coerceIn(0f, 1f))
            Text("Sound level", color = Color.White, style = MaterialTheme.typography.labelMedium)
            LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(onClick = { ViewerService.setMuted(!st.muted) }) {
                    Text(if (st.muted) "Unmute" else "Mute")
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = onClose,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("Stop watching") }
            }
            Text(
                "Lock the phone to keep listening in the background.",
                color = Color(0xFFBBBBBB), style = MaterialTheme.typography.bodySmall,
            )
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
