package com.babycam.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.pairing.PairingStore
import com.babycam.service.CameraStreamService
import com.babycam.service.ViewerService

@Composable
fun HomeScreen(onCamera: () -> Unit, onViewer: () -> Unit, onOpenWatch: () -> Unit) {
    val cam by CameraStreamService.state.collectAsStateWithLifecycle()
    val viewer by ViewerService.state.collectAsStateWithLifecycle()
    NotificationPermissionRequest()

    Scaffold { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("BabyCam", style = MaterialTheme.typography.displaySmall)
            Text("This phone: ${PairingStore.deviceName}", style = MaterialTheme.typography.bodyMedium)
            RoleCard(
                title = "Use as Camera",
                description = "Place this phone near the baby. It streams video and sound to paired viewers on your Wi-Fi.",
                badge = if (cam.running) "Camera is running – tap to open" else null,
                onClick = onCamera,
            )
            RoleCard(
                title = "Use as Viewer",
                description = "Watch and listen to a paired camera phone.",
                badge = if (viewer.active) "Viewer is active – tap to open" else null,
                onClick = if (viewer.active) onOpenWatch else onViewer,
            )
            Text(
                "Works only on your local network. Video and sound never leave your Wi-Fi.",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun RoleCard(title: String, description: String, badge: String?, onClick: () -> Unit) {
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(description, style = MaterialTheme.typography.bodyMedium)
            if (badge != null) {
                Text(badge, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun NotificationPermissionRequest() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
