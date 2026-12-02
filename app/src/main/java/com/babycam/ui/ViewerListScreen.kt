package com.babycam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.motion.RemoteClips
import com.babycam.pairing.PairingStore
import com.babycam.pairing.Peer

@Composable
fun ViewerListScreen(onBack: () -> Unit, onScan: () -> Unit, onWatch: (String) -> Unit) {
    val cameras by PairingStore.cameras.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<Peer?>(null) }
    val c = MaterialTheme.colorScheme
    val ctx = LocalContext.current

    Scaffold(
        containerColor = c.background,
        topBar = { BabyTopBar(stringResource(R.string.role_viewer), onBack) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onScan,
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(stringResource(R.string.pair_camera), style = MaterialTheme.typography.titleMedium) },
                shape = MaterialTheme.shapes.medium,
                containerColor = c.primary,
                contentColor = c.onPrimary,
            )
        },
    ) { pad ->
        Column(Modifier.scaffoldBody(pad).fillMaxSize()) {
            // This phone's Wi-Fi, to compare with the name shown on the camera phone.
            WifiPill(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 12.dp))
            if (cameras.isEmpty()) {
                Box(
                    Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = if (isLandscape()) 8.dp else 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            Modifier.size(72.dp).background(c.surfaceContainerHigh, RoundedCornerShape(24.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.ic_videocam), null, tint = c.primary, modifier = Modifier.size(34.dp))
                        }
                        Text(stringResource(R.string.no_cameras), style = MaterialTheme.typography.titleLarge)
                        Text(
                            stringResource(R.string.no_cameras_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                // One column on a phone held upright; side by side when there is room, e.g. in landscape.
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 320.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            stringResource(R.string.your_cameras),
                            style = MaterialTheme.typography.labelLarge,
                            color = c.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                        )
                    }
                    items(cameras, key = { it.id }) { cam ->
                        Card(
                            onClick = { onWatch(cam.id) },
                            shape = MaterialTheme.shapes.large,
                            colors = CardDefaults.cardColors(containerColor = c.surfaceContainerHigh, contentColor = c.onSurface),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Box(
                                    Modifier.size(48.dp).background(c.secondaryContainer, RoundedCornerShape(16.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(painterResource(R.drawable.ic_videocam), null, tint = c.onSecondaryContainer, modifier = Modifier.size(24.dp))
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(cam.name, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        cam.ip?.let { stringResource(R.string.tap_to_watch_last_seen, it) } ?: stringResource(R.string.tap_to_watch),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = c.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { confirmDelete = cam }) {
                                    Icon(Icons.Filled.Delete, stringResource(R.string.unpair_named, cam.name), tint = c.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmDelete?.let { peer ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = c.surfaceContainerHigh,
            title = { Text(stringResource(R.string.unpair_question, peer.name)) },
            text = { Text(stringResource(R.string.unpair_text)) },
            confirmButton = {
                TextButton(onClick = {
                    PairingStore.removeCamera(peer.id)
                    RemoteClips.deleteCache(ctx, peer.id)
                    confirmDelete = null
                }) { Text(stringResource(R.string.unpair), color = c.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
