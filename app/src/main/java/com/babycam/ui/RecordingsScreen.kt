package com.babycam.ui

import android.graphics.BitmapFactory
import android.net.Uri
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.WindowManager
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.babycam.R
import com.babycam.motion.ClipDataSource
import com.babycam.motion.ClipInfo
import com.babycam.motion.ClipStore
import com.babycam.motion.RemoteClips
import com.babycam.pairing.PairingStore
import com.babycam.service.LibraryClient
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
            ClipRowState(onTap = { ClipStore.video(clip.id)?.let { play(PlaySource.Local(it)) } })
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

/**
 * Clips on the camera this phone is watching. A tap plays the clip straight from the camera; the player offers to
 * download it to this phone's videos.
 */
@Composable
fun RemoteRecordingsScreen(cameraId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val st by RemoteClips.state.collectAsStateWithLifecycle()
    val status by LibraryClient.status.collectAsStateWithLifecycle()
    val cameras by PairingStore.cameras.collectAsStateWithLifecycle()
    var playing by remember { mutableStateOf<PlaySource?>(null) }

    // Connects to the camera phone while this screen is open, whether or not it is in camera mode.
    DisposableEffect(cameraId) {
        LibraryClient.open(ctx, cameraId)
        onDispose { LibraryClient.close() }
    }
    LaunchedEffect(st.available) { if (st.available) RemoteClips.refresh() }

    RecordingsList(
        title = cameras.firstOrNull { it.id == cameraId }?.name ?: stringResource(R.string.recordings_remote_title),
        notice = when {
            st.available -> null
            status == LibraryClient.Status.OUTDATED -> stringResource(R.string.library_camera_outdated)
            status == LibraryClient.Status.UNREACHABLE ->
                stringResource(if (st.clips.isEmpty()) R.string.library_unreachable else R.string.library_unreachable_cached)
            else -> stringResource(R.string.library_connecting)
        },
        clips = st.clips,
        onBack = onBack,
        thumb = { clip ->
            LaunchedEffect(clip.id, st.available) { if (st.available) RemoteClips.loadThumb(clip.id) }
            st.thumbs[clip.id]
        },
        row = { clip, _ ->
            ClipRowState(
                progress = if (st.downloading == clip.id) st.progress else null,
                failed = st.failed == clip.id,
                saved = clip.id in st.saved,
                onTap = {
                    // A copy fetched earlier plays from this phone; otherwise it streams from the camera.
                    val f = st.ready[clip.id]
                    if (f != null) playing = PlaySource.Local(f, clip)
                    else if (st.available) playing = PlaySource.Remote(clip)
                },
            )
        },
        onDelete = { RemoteClips.delete(it.id) },
        empty = if (st.available && st.loaded && !st.loading) stringResource(R.string.recordings_empty_remote) else null,
        loading = st.available && st.loading,
        onRefresh = if (st.available) ({ RemoteClips.refresh() }) else null,
        playing = playing,
        onClosePlayer = { playing = null },
    )
}

/** What the player shows: a file on this phone, or a clip read from the camera as it plays. */
private sealed interface PlaySource {
    /** Set for a camera clip, which can then be downloaded from the player. */
    val remoteClip: ClipInfo?

    data class Local(val file: File, override val remoteClip: ClipInfo? = null) : PlaySource
    data class Remote(override val remoteClip: ClipInfo) : PlaySource
}

private class ClipRowState(
    val progress: Float? = null,
    val failed: Boolean = false,
    val saved: Boolean = false,
    val onTap: () -> Unit,
)

@Composable
private fun RecordingsList(
    title: String,
    clips: List<ClipInfo>,
    notice: String? = null,
    onBack: () -> Unit,
    thumb: @Composable (ClipInfo) -> File?,
    row: @Composable (ClipInfo, play: (PlaySource) -> Unit) -> ClipRowState,
    onDelete: (ClipInfo) -> Unit,
    empty: String?,
    loading: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    onDeleteAll: (() -> Unit)? = null,
    playing: PlaySource? = null,
    onClosePlayer: (() -> Unit)? = null,
) {
    // The baby's pictures stay out of screenshots and the Recents thumbnail, like the live view.
    SecureWindow()
    val c = MaterialTheme.colorScheme
    var localPlaying by remember { mutableStateOf<PlaySource?>(null) }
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
      val side = readableSidePadding()
      Column(Modifier.scaffoldBody(pad).fillMaxSize()) {
        if (notice != null) {
            Text(
                notice,
                style = MaterialTheme.typography.bodyMedium,
                color = c.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = side).padding(bottom = 10.dp)
                    .background(c.surfaceContainerLow, MaterialTheme.shapes.large).padding(14.dp),
            )
        }
        if (clips.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                if (empty != null) Text(empty, style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = side, end = side, bottom = 24.dp),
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
                if (state.saved) add(stringResource(R.string.recordings_saved))
            }.joinToString(" · ")
            Text(details, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            when {
                state.progress != null -> LinearProgressIndicator(
                    progress = { state.progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                state.failed -> Text(stringResource(R.string.recordings_download_failed), style = MaterialTheme.typography.bodySmall, color = c.error)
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

/**
 * Full-screen playback, kept out of screenshots like the live picture. A camera clip plays while it is being read
 * from the camera; a Download button saves it to this phone's videos.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ClipPlayer(source: PlaySource, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var problem by remember(source) { mutableStateOf(false) }
    val player = remember(source) {
        ExoPlayer.Builder(ctx).build().apply {
            when (source) {
                is PlaySource.Local -> setMediaItem(MediaItem.fromUri(Uri.fromFile(source.file)))
                is PlaySource.Remote -> setMediaSource(
                    ProgressiveMediaSource.Factory { ClipDataSource() }
                        .createMediaSource(MediaItem.fromUri(ClipDataSource.uriFor(source.remoteClip.id)))
                )
            }
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    problem = true
                }
            })
            playWhenReady = true
            prepare()
        }
    }
    DisposableEffect(player) {
        onDispose {
            player.release()
            if (source is PlaySource.Remote) RemoteClips.closeStream(source.remoteClip.id)
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { }
        }
        Box(Modifier.fillMaxSize().background(Nightlight.Video)) {
            AndroidView(
                factory = { PlayerView(it).apply { this.player = player } },
                modifier = Modifier.fillMaxSize(),
            )
            if (problem) {
                Text(
                    stringResource(R.string.recordings_play_failed),
                    color = Nightlight.OnCoral,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.align(Alignment.Center).padding(32.dp)
                        .background(Nightlight.Coral, MaterialTheme.shapes.large).padding(horizontal = 18.dp, vertical = 12.dp),
                )
            }
            FilledIconButton(
                onClick = onClose,
                modifier = Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Nightlight.GlassLight, contentColor = Nightlight.Ink),
            ) { Icon(Icons.Filled.Close, stringResource(R.string.recordings_close)) }
            source.remoteClip?.let { clip ->
                DownloadButton(clip, Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp))
            }
        }
    }
}

/** Saves a camera clip to this phone's videos, with its progress, and says when it is done. */
@Composable
private fun DownloadButton(clip: ClipInfo, modifier: Modifier) {
    val st by RemoteClips.state.collectAsStateWithLifecycle()
    val label = when {
        clip.id in st.saved -> stringResource(R.string.recordings_saved_to_videos)
        st.downloading == clip.id -> stringResource(R.string.recordings_downloading, (st.progress * 100).toInt())
        st.failed == clip.id -> stringResource(R.string.recordings_download_failed)
        else -> stringResource(R.string.recordings_download)
    }
    val enabled = clip.id !in st.saved && st.downloading == null && (st.available || clip.id in st.ready)
    Button(
        onClick = { RemoteClips.download(clip.id) },
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Nightlight.Amber, contentColor = Nightlight.OnAmber,
            disabledContainerColor = Nightlight.GlassLight, disabledContentColor = Nightlight.Ink,
        ),
        modifier = modifier,
    ) { Text(label, style = MaterialTheme.typography.labelLarge) }
}
