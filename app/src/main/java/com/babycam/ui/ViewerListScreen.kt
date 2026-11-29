package com.babycam.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.pairing.PairingStore
import com.babycam.pairing.Peer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerListScreen(onBack: () -> Unit, onScan: () -> Unit, onWatch: (String) -> Unit) {
    val cameras by PairingStore.cameras.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<Peer?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Viewer") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onScan,
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("Pair camera") },
            )
        },
    ) { pad ->
        if (cameras.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "No cameras paired yet.\n\nOn the other phone choose \"Use as Camera\", then tap " +
                        "\"Pair camera\" here and scan the QR code it shows.",
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(Modifier.padding(pad).fillMaxSize()) {
                items(cameras, key = { it.id }) { cam ->
                    ListItem(
                        headlineContent = { Text(cam.name) },
                        supportingContent = { Text(cam.ip?.let { "Tap to watch · last seen at $it" } ?: "Tap to watch") },
                        trailingContent = {
                            IconButton(onClick = { confirmDelete = cam }) { Icon(Icons.Filled.Delete, "Unpair ${cam.name}") }
                        },
                        modifier = Modifier.clickable { onWatch(cam.id) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    confirmDelete?.let { peer ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Unpair ${peer.name}?") },
            text = { Text("You will need to scan its QR code again to watch it.") },
            confirmButton = {
                TextButton(onClick = {
                    PairingStore.removeCamera(peer.id)
                    confirmDelete = null
                }) { Text("Unpair") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}
