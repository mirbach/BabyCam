package com.babycam.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.pairing.PairingStore
import com.babycam.service.CameraStreamService
import com.babycam.service.ViewerService

@Composable
fun HomeScreen(onCamera: () -> Unit, onViewer: () -> Unit, onOpenWatch: () -> Unit) {
    val cam by CameraStreamService.state.collectAsStateWithLifecycle()
    val viewer by ViewerService.state.collectAsStateWithLifecycle()
    val c = MaterialTheme.colorScheme
    NotificationPermissionRequest()

    Scaffold(containerColor = c.background) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(44.dp).background(c.surfaceContainerHigh, RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_moon), null, tint = c.primary, modifier = Modifier.size(24.dp))
                }
                Column {
                    Text("BabyCam", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "This phone: ${PairingStore.deviceName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.onSurfaceVariant,
                    )
                }
            }
            Text(
                "How should this phone help?",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(top = 8.dp),
            )
            RoleCard(
                icon = R.drawable.ic_videocam,
                title = "Camera",
                description = "Place near the baby. Streams video and sound to your paired phones.",
                badge = if (cam.running) "Running" else null,
                highlighted = true,
                onClick = onCamera,
            )
            RoleCard(
                icon = R.drawable.ic_smartphone,
                title = "Viewer",
                description = "Watch and listen to a paired camera.",
                badge = if (viewer.active) "Watching" else null,
                highlighted = false,
                onClick = if (viewer.active) onOpenWatch else onViewer,
            )
            Spacer(Modifier.size(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(painterResource(R.drawable.ic_lock), null, tint = c.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Text(
                    "Stays on your Wi-Fi. Video and sound never leave your home.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RoleCard(
    @DrawableRes icon: Int,
    title: String,
    description: String,
    badge: String?,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) c.surfaceContainerHigh else c.surfaceContainerLow,
            contentColor = c.onSurface,
        ),
        border = if (highlighted) null else BorderStroke(1.dp, c.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(52.dp).background(
                        if (highlighted) c.primary else c.secondaryContainer,
                        RoundedCornerShape(18.dp),
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(icon), null,
                        tint = if (highlighted) c.onPrimary else c.onSecondaryContainer,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (badge != null) {
                    Text(
                        badge,
                        style = MaterialTheme.typography.labelLarge,
                        color = c.onPrimary,
                        modifier = Modifier.background(c.primary, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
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
