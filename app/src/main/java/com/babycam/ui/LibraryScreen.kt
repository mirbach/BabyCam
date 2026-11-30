package com.babycam.ui

import android.graphics.BitmapFactory
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.motion.ClipInfo
import com.babycam.motion.ClipStore
import com.babycam.motion.RemoteClips
import com.babycam.pairing.PairingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

/** Newest recordings known on this phone: from paired cameras (as last seen) and from this phone as camera. */
private class LibraryPreview(val count: Int, val latest: ClipInfo?, val thumbs: List<File>)

@Composable
private fun libraryPreview(): LibraryPreview? {
    val ctx = LocalContext.current
    val cameras by PairingStore.cameras.collectAsStateWithLifecycle()
    val local by ClipStore.clips.collectAsStateWithLifecycle()
    val remote by RemoteClips.state.collectAsStateWithLifecycle()
    val preview by produceState<LibraryPreview?>(null, cameras, local, remote.clips, remote.thumbs) {
        value = withContext(Dispatchers.IO) {
            val all = cameras.flatMap { RemoteClips.cachedPreview(ctx, it.id) } +
                local.map { it to ClipStore.thumb(it.id) }
            val sorted = all.sortedByDescending { it.first.start }
            LibraryPreview(sorted.size, sorted.firstOrNull()?.first, sorted.mapNotNull { it.second }.take(3))
        }
    }
    return preview
}

/** Home screen tile: the newest recordings at a glance; opens the library. */
@Composable
fun LibraryTile(onOpen: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val preview = libraryPreview()
    // Pictures of the baby stay out of screenshots, as on the other screens that show them.
    if (!preview?.thumbs.isNullOrEmpty()) SecureWindow()
    Card(
        onClick = onOpen,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = c.surfaceContainerLow, contentColor = c.onSurface),
        border = BorderStroke(1.dp, c.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val thumbs = preview?.thumbs.orEmpty()
                repeat(3) { i ->
                    Box(
                        Modifier.weight(1f).aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(Nightlight.Video),
                        contentAlignment = Alignment.Center,
                    ) {
                        val image = thumbs.getOrNull(i)?.let { thumbImage(it) }
                        if (image != null) {
                            Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        if (i == 0) {
                            Icon(
                                Icons.Filled.PlayArrow, null, tint = Nightlight.Ink,
                                modifier = Modifier.size(28.dp).background(Nightlight.GlassLight, RoundedCornerShape(50)).padding(4.dp),
                            )
                        }
                    }
                }
            }
            Text(stringResource(R.string.library_title), style = MaterialTheme.typography.titleLarge)
            val latest = preview?.latest
            Text(
                if (latest == null) stringResource(R.string.library_tile_empty)
                else pluralStringResource(
                    R.plurals.library_tile_text, preview.count, preview.count,
                    DateFormat.getTimeFormat(ctx).format(Date(latest.start)),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = c.onSurfaceVariant,
            )
        }
    }
}

/** Where recordings come from: each paired camera, and this phone if it recorded as the camera. */
@Composable
fun LibraryScreen(onBack: () -> Unit, onCamera: (String) -> Unit, onLocal: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val cameras by PairingStore.cameras.collectAsStateWithLifecycle()
    val local by ClipStore.clips.collectAsStateWithLifecycle()
    Scaffold(
        containerColor = c.background,
        topBar = { BabyTopBar(stringResource(R.string.library_title), onBack) },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp).padding(bottom = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (cameras.isEmpty() && local.isEmpty()) {
                Text(stringResource(R.string.library_nothing), style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
            }
            cameras.forEach { cam ->
                SourceRow(cam.name, stringResource(R.string.library_source_camera)) { onCamera(cam.id) }
            }
            if (local.isNotEmpty()) {
                SourceRow(
                    stringResource(R.string.recordings_local_title),
                    pluralStringResource(R.plurals.library_source_local, local.size, local.size),
                    onLocal,
                )
            }
        }
    }
}

@Composable
private fun SourceRow(title: String, subtitle: String, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = c.surfaceContainerHigh, contentColor = c.onSurface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
    }
}

@Composable
private fun thumbImage(file: File): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }.getOrNull() }
    }
    return image
}
