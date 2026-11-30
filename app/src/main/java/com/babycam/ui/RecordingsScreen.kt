package com.babycam.ui

import android.graphics.BitmapFactory
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.WindowManager
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.motion.ClipInfo
import com.babycam.motion.ClipStore
import com.babycam.motion.RemoteClips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

/** Clips recorded on this phone as the camera. */
@Composable
fun LocalRecordingsScreen(onBack: () -> Unit) {
    val clips by ClipStore.clips.collectAsStateWithLifecycle()
    var confirmAll by remember { mutableStateOf(false) }
    RecordingsList(
        title = stringResource(R.string.recordings_local_title),
        clips = clips,
        onBack = onBack,
        thumb = { ClipStore.thumb(it.id) },
        row = { clip, play ->
            ClipRowState(ready = true, onTap = { ClipStore.video(clip.id)?.let(play) })
        },
        onDelete = { ClipStore.delete(it.id) },
        empty = stringResource(R.string.recordings_empty_local),
        onDeleteAll = { confirmAll = true },
    )
    if (confirmAll) {
        ConfirmDialog(
            title = stringResource(R.string.recordings_delete_all_question),
            confirm = stringResource(R.string.recordings_delete_all),
            onConfirm = { ClipStore.deleteAll(); confirmAll = false },
            onDismiss = { confirmAll = false },
        )
    }
}

/** Clips on the camera this phone is watching, fetched over the paired connection. */
@Composable
fun RemoteRecordingsScreen(onBack: () -> Unit) {
    val st by RemoteClips.state.collectAsStateWithLifecycle()
    var wantPlay by rememberSaveable { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(st.available) { if (st.available) RemoteClips.refresh() }
    // Plays the clip the user tapped as soon as it has arrived.
    LaunchedEffect(st.ready, wantPlay) {
        val f = wantPlay?.let { st.ready[it] } ?: return@LaunchedEffect
        wantPlay = null
        playing = f
    }

    RecordingsList(
        title = stringResource(R.string.recordings_remote_title),
        clips = st.clips,
        onBack = onBack,
        thumb = { clip ->
            LaunchedEffect(clip.id, st.available) { if (st.available) RemoteClips.loadThumb(clip.id) }
            st.thumbs[clip.id]
        },
        row = { clip, _ ->
            ClipRowState(
                ready = st.ready.containsKey(clip.id),
                progress = if (st.downloading == clip.id) st.progress else null,
                failed = st.failed == clip.id,
                onTap = {
                    val f = st.ready[clip.id]
                    if (f != null) playing = f
                    else if (st.available && st.downloading == null) {
                        wantPlay = clip.id
                        RemoteClips.fetch(clip.id)
                    }
                },
            )
        },
        onDelete = { RemoteClips.delete(it.id) },
        empty = when {
            !st.available -> stringResource(R.string.recordings_not_connected)
            st.loading || !st.loaded -> null
            else -> stringResource(R.string.recordings_empty_remote)
        },
        loading = st.available && st.loading,
        onRefresh = if (st.available) ({ RemoteClips.refresh() }) else null,
        playing = playing,
        onClosePlayer = { playing = null },
    )
}

private class ClipRowState(
    val ready: Boolean,
    val progress: Float? = null,
    val failed: Boolean = false,
    val onTap: () -> Unit,
)

@Composable
private fun RecordingsList(
    title: String,
    clips: List<ClipInfo>,
    onBack: () -> Unit,
    thumb: @Composable (ClipInfo) -> File?,
    row: @Composable (ClipInfo, play: (File) -> Unit) -> ClipRowState,
    onDelete: (ClipInfo) -> Unit,
    empty: String?,
    loading: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    onDeleteAll: (() -> Unit)? = null,
    playing: File? = null,
    onClosePlayer: (() -> Unit)? = null,
) {
    // The baby's pictures stay out of screenshots and the Recents thumbnail, like the live view.
    SecureWindow()
    val c = MaterialTheme.colorScheme
    var localPlaying by remember { mutableStateOf<File?>(null) }
    var confirmDelete by remember { mutableStateOf<ClipInfo?>(null) }

    Scaffold(
        containerColor = c.background,
        topBar = {
            BabyTopBar(title, onBack) {
                if (loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                if (onRefresh != null) {
                    IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, stringResource(R.string.recordings_refresh)) }
                }
            }
        },
    ) { pad ->
        if (clips.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                if (empty != null) Text(empty, style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                Modifier.padding(pad).fillMaxSize(),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(clips, key = { it.id }) { clip ->
                    val state = row(clip) { localPlaying = it }
                    ClipRow(clip, thumb(clip), state, onDelete = { confirmDelete = clip })
                }
                if (onDeleteAll != null) item {
                    TextButton(onClick = onDeleteAll, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.recordings_delete_all), color = c.error)
                    }
                }
            }
        }
    }

    confirmDelete?.let { clip ->
        ConfirmDialog(
            title = stringResource(R.string.recordings_delete_question),
            confirm = stringResource(R.string.recordings_delete),
            onConfirm = { onDelete(clip); confirmDelete = null },
            onDismiss = { confirmDelete = null },
        )
    }
    val show = playing ?: localPlaying
    if (show != null) ClipPlayer(show, onClose = { localPlaying = null; onClosePlayer?.invoke() })
}

@Composable
private fun ClipRow(clip: ClipInfo, thumbFile: File?, state: ClipRowState, onDelete: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(c.surfaceContainerHigh)
            .clickable(onClick = state.onTap).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(width = 128.dp, height = 72.dp).clip(MaterialTheme.shapes.medium).background(Nightlight.Video),
            contentAlignment = Alignment.Center,
        ) {
            val image = thumbnail(thumbFile)
            if (image != null) {
                Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Icon(
                Icons.Filled.PlayArrow, null, tint = Nightlight.Ink,
                modifier = Modifier.size(28.dp).background(Nightlight.GlassLight, CircleShape).padding(4.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val date = Date(clip.start)
            Text(
                "${DateFormat.getMediumDateFormat(ctx).format(date)}, ${DateFormat.getTimeFormat(ctx).format(date)}",
                style = MaterialTheme.typography.titleSmall,
            )
            val seconds = clip.dur / 1000
            val details = buildList {
                add("%d:%02d".format(seconds / 60, seconds % 60))
                add(Formatter.formatShortFileSize(ctx, clip.size))
                if (clip.snd) add(stringResource(R.string.recordings_with_sound))
            }.joinToString(" · ")
            Text(details, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            when {
                state.progress != null -> LinearProgressIndicator(
                    progress = { state.progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                state.failed -> Text(stringResource(R.string.recordings_fetch_failed), style = MaterialTheme.typography.bodySmall, color = c.error)
            }
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Filled.Delete, stringResource(R.string.recordings_delete), tint = c.onSurfaceVariant)
        }
    }
}

@Composable
private fun thumbnail(file: File?): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null, file) {
        value = file?.let { f ->
            withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() }
        }
    }
    return image
}

@Composable
private fun ConfirmDialog(title: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surfaceContainerHigh,
        title = { Text(title) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = c.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Full-screen playback of a clip file, kept out of screenshots like the live picture. */
@Composable
private fun ClipPlayer(file: File, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { }
        }
        Box(Modifier.fillMaxSize().background(Nightlight.Video)) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        val controller = MediaController(ctx)
                        controller.setAnchorView(this)
                        setMediaController(controller)
                        setVideoPath(file.path)
                        setOnPreparedListener { start() }
                    }
                },
                onRelease = { it.stopPlayback() },
                modifier = Modifier.align(Alignment.Center).fillMaxWidth(),
            )
            FilledIconButton(
                onClick = onClose,
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().navigationBarsPadding().padding(16.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Nightlight.GlassLight, contentColor = Nightlight.Ink),
            ) { Icon(Icons.Filled.Close, stringResource(R.string.recordings_close)) }
        }
    }
}
