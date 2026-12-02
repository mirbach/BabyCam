package com.babycam.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.service.ViewerService
import com.babycam.service.ViewerService.Status
import com.babycam.service.VpnWatcher
import kotlin.math.sqrt
import kotlinx.coroutines.delay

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
fun WatchScreen(onSettings: () -> Unit, onClose: () -> Unit) {
    val st by ViewerService.state.collectAsStateWithLifecycle()
    val vpn by VpnWatcher.active.collectAsStateWithLifecycle()
    BackHandler(onBack = onClose)
    SecureWindow()
    val streaming = st.status == Status.STREAMING
    val zoom = remember { VideoZoom() }

    BoxWithConstraints(Modifier.fillMaxSize().background(Nightlight.Video)) {
        // On its side the picture goes full screen, system bars hidden. The controls float over it at
        // the end and fade away a few seconds after the last touch; a tap on the picture brings them back.
        val landscape = maxWidth > maxHeight
        val pane = (maxWidth - maxHeight * 16f / 9f).coerceIn(248.dp, 340.dp)
        var controlsShown by remember { mutableStateOf(true) }
        var lastTouch by remember { mutableLongStateOf(0L) }
        val autoHide = landscape && streaming
        LaunchedEffect(autoHide, controlsShown, lastTouch) {
            if (autoHide && controlsShown) {
                delay(CONTROLS_HIDE_MS)
                controlsShown = false
            }
        }
        val showControls = !autoHide || controlsShown
        ImmersiveMode(landscape)

        // The same video surface in both layouts, so turning the phone does not restart the picture.
        Box(Modifier.fillMaxSize()) {
            RtcVideo(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val o = zoom.clamped()
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = o.x
                    translationY = o.y
                },
                key = Unit,
                attach = { ViewerService.videoSink.setTarget(it) },
                detach = { ViewerService.videoSink.setTarget(null) },
                keepScreenOn = true,
                onFrameSize = { w, h -> zoom.frame = IntSize(w, h) },
            )
            // Pinch to zoom, drag to move the zoomed picture, double tap to zoom in or back out.
            Box(
                Modifier.fillMaxSize()
                    .onSizeChanged { zoom.container = it }
                    .pointerInput(zoom) {
                        detectTransformGestures { centroid, pan, factor, _ -> zoom.transform(centroid, pan, factor) }
                    }
                    .pointerInput(zoom, landscape) {
                        detectTapGestures(
                            onTap = {
                                if (landscape) {
                                    controlsShown = !controlsShown
                                    lastTouch = SystemClock.uptimeMillis()
                                }
                            },
                            onDoubleTap = { zoom.toggleAt(it) },
                        )
                    }
            )
            if (!streaming) ConnectingCard(st, onClose, Modifier.align(Alignment.Center))
            CameraWarning(st, Modifier.align(Alignment.Center))
        }

        if (landscape) {
            AnimatedVisibility(
                visible = showControls,
                enter = fadeIn() + slideInHorizontally { it / 4 },
                exit = fadeOut() + slideOutHorizontally { it / 4 },
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                WatchSidePane(
                    st, vpn, onSettings, onClose,
                    Modifier.fillMaxHeight()
                        .windowInsetsPadding(WindowInsets.safeDrawing).padding(PaneMargin).width(pane)
                        // Any touch on the pane keeps it up a little longer.
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial)
                                    lastTouch = SystemClock.uptimeMillis()
                                }
                            }
                        },
                )
            }
            // With the controls away, still show what must not be missed.
            if (!showControls) {
                Column(
                    Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MotionPill(st)
                    if (st.muted) {
                        StatusPill(
                            stringResource(R.string.watch_muted),
                            dot = Nightlight.Amber,
                            container = Nightlight.GlassLight,
                            content = Nightlight.Ink,
                        )
                    }
                }
            }
        } else {
            Column(
                Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LivePill(st)
                    Spacer(Modifier.weight(1f))
                    st.cameraBattery?.let { BatteryPill(level = it, charging = st.cameraCharging) }
                }
                MotionPill(st)
                ViewerWifiPill()
            }

            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(12.dp)
                    .background(Nightlight.Glass, RoundedCornerShape(32.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SoundMeter(level = meterLevel(st))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MuteButton(st)
                    Spacer(Modifier.size(12.dp))
                    SettingsButton(onSettings)
                    Spacer(Modifier.weight(1f))
                    StopButton(onClose)
                }
                WatchHints(st, vpn)
            }
        }
    }
}

/** How long the landscape controls stay up after the last touch. */
private const val CONTROLS_HIDE_MS = 4_000L

/** Most the picture can be zoomed, and how far a double tap zooms in. */
private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * Zoom and position of the live picture. The picture is scaled about the centre of the screen and
 * then moved by [offset], which is kept so that the picture's edge never comes further in than the
 * screen's edge: at any zoom every part of the picture can be reached, but nothing beyond it.
 */
private class VideoZoom {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    /** Size of the area the picture is drawn in. */
    var container by mutableStateOf(IntSize.Zero)

    /** Size of the video frames (after rotation); zero until the first frame. */
    var frame by mutableStateOf(IntSize.Zero)

    /** [offset] limited to what the current zoom and sizes allow, e.g. after the phone turned. */
    fun clamped(): Offset = clamp(offset, scale)

    /** A pinch or drag: zoom by [factor] about [centroid], then move by [pan]. */
    fun transform(centroid: Offset, pan: Offset, factor: Float) {
        val newScale = (scale * factor).coerceIn(1f, MAX_ZOOM)
        val center = Offset(container.width / 2f, container.height / 2f)
        val fromCenter = centroid - center
        // Keep the point under the fingers under the fingers.
        val moved = (clamped() - fromCenter) * (newScale / scale) + fromCenter + pan
        scale = newScale
        offset = clamp(moved, newScale)
    }

    /** Double tap: zoom in on [point], or back out to the whole picture. */
    fun toggleAt(point: Offset) {
        if (scale > 1.01f) {
            scale = 1f
            offset = Offset.Zero
        } else {
            transform(point, Offset.Zero, DOUBLE_TAP_ZOOM / scale)
        }
    }

    private fun clamp(o: Offset, s: Float): Offset {
        val cw = container.width.toFloat()
        val ch = container.height.toFloat()
        if (cw <= 0f || ch <= 0f) return Offset.Zero
        // The picture is fitted into the area, so it may be narrower or shorter than it.
        var vw = cw
        var vh = ch
        if (frame.width > 0 && frame.height > 0) {
            val fit = minOf(cw / frame.width, ch / frame.height)
            vw = frame.width * fit
            vh = frame.height * fit
        }
        val mx = maxOf(0f, (vw * s - cw) / 2f)
        val my = maxOf(0f, (vh * s - ch) / 2f)
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
}

/** Hides the status and navigation bars while [on]; a swipe from the edge shows them for a moment. */
@Composable
private fun ImmersiveMode(on: Boolean) {
    val activity = LocalActivity.current
    DisposableEffect(activity, on) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (on && controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (on) controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

/** Space around the landscape control pane. */
private val PaneMargin = 12.dp

/**
 * Landscape controls: status pills at the top, sound and buttons at the bottom, in a floating
 * pane beside the picture. On a short screen the whole pane scrolls.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchSidePane(
    st: ViewerService.State,
    vpn: Boolean,
    onSettings: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier.background(Nightlight.Glass, RoundedCornerShape(28.dp))) {
        val minHeight = maxHeight
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = minHeight).padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LivePill(st)
                    st.cameraBattery?.let { BatteryPill(level = it, charging = st.cameraCharging) }
                    MotionPill(st)
                    ViewerWifiPill()
                }
                Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    SoundMeter(level = meterLevel(st), stacked = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MuteButton(st, size = 56.dp)
                        SettingsButton(onSettings, size = 56.dp)
                    }
                    StopButton(onClose, Modifier.fillMaxWidth(), height = 56.dp)
                    WatchHints(st, vpn)
                }
            }
        }
    }
}

/** Camera name, and "Live" once the picture is there. */
@Composable
private fun LivePill(st: ViewerService.State) {
    val streaming = st.status == Status.STREAMING
    val name = st.cameraName ?: stringResource(R.string.role_camera)
    StatusPill(
        if (streaming) stringResource(R.string.watch_live, name) else name,
        dot = if (streaming) Nightlight.Amber else Nightlight.Muted,
        container = Nightlight.GlassLight,
        content = Nightlight.Ink,
    )
}

@Composable
private fun MotionPill(st: ViewerService.State) {
    if (st.status != Status.STREAMING || !st.motion) return
    StatusPill(
        stringResource(R.string.watch_motion),
        dot = Nightlight.Coral,
        container = Nightlight.GlassLight,
        content = Nightlight.Ink,
    )
}

/** The viewer's own Wi-Fi, to compare with the name shown on the camera phone. */
@Composable
private fun ViewerWifiPill() {
    WifiPill(
        container = Nightlight.GlassLight,
        content = Nightlight.Ink,
        muted = Nightlight.Muted,
        accent = Nightlight.Amber,
    )
}

/** Not streaming yet (or any more): what is happening, the pairing code to compare, or a way back. */
@Composable
private fun ConnectingCard(st: ViewerService.State, onClose: () -> Unit, modifier: Modifier) {
    Column(
        modifier.padding(32.dp).background(Nightlight.Glass, RoundedCornerShape(28.dp)).padding(24.dp),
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
        val code = st.pairCode
        if (st.status == Status.APPROVAL && code != null) {
            Text(
                code,
                color = Nightlight.Amber,
                // Digits read left to right in every language.
                style = MaterialTheme.typography.displayMedium.copy(textDirection = TextDirection.Ltr),
                modifier = Modifier.semantics { contentDescription = code.toList().joinToString(" ") },
            )
        }
        if (st.status == Status.ERROR) {
            Button(
                onClick = onClose,
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Nightlight.Amber, contentColor = Nightlight.OnAmber),
            ) { Text(stringResource(R.string.back), style = MaterialTheme.typography.titleMedium) }
        }
    }
}

/** Connected but something is wrong on the camera side: say so over the picture. */
@Composable
private fun CameraWarning(st: ViewerService.State, modifier: Modifier) {
    val warning = when {
        st.status != Status.STREAMING -> null
        st.cameraProblem != null -> st.cameraProblem
        st.videoStalled -> stringResource(R.string.watch_frozen)
        else -> null
    } ?: return
    Text(
        warning,
        color = Nightlight.OnCoral,
        style = MaterialTheme.typography.titleSmall,
        textAlign = TextAlign.Center,
        modifier = modifier.padding(32.dp)
            .background(Nightlight.Coral, RoundedCornerShape(20.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
    )
}

private fun meterLevel(st: ViewerService.State): Float =
    if (st.muted) 0f else sqrt(st.audioLevel.coerceIn(0f, 1f))

@Composable
private fun MuteButton(st: ViewerService.State, size: Dp = 64.dp) {
    FilledIconButton(
        onClick = { ViewerService.setMuted(!st.muted) },
        modifier = Modifier.size(size),
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = if (st.muted) Nightlight.Amber else Nightlight.Card,
            contentColor = if (st.muted) Nightlight.OnAmber else Nightlight.Ink,
        ),
    ) {
        Icon(
            painterResource(if (st.muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up),
            contentDescription = stringResource(if (st.muted) R.string.watch_unmute else R.string.watch_mute),
            modifier = Modifier.size(26.dp),
        )
    }
}

@Composable
private fun SettingsButton(onSettings: () -> Unit, size: Dp = 64.dp) {
    FilledIconButton(
        onClick = onSettings,
        modifier = Modifier.size(size),
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Nightlight.Card, contentColor = Nightlight.Ink),
    ) {
        Icon(Icons.Filled.Settings, stringResource(R.string.watch_settings), modifier = Modifier.size(26.dp))
    }
}

@Composable
private fun StopButton(onClose: () -> Unit, modifier: Modifier = Modifier, height: Dp = 64.dp) {
    Button(
        onClick = onClose,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = Nightlight.Coral, contentColor = Nightlight.OnCoral),
        modifier = modifier.height(height),
    ) { Text(stringResource(R.string.watch_stop), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 12.dp)) }
}

/** VPN warning, the battery shortcut and the lock-screen (or muted) hint under the controls. */
@Composable
private fun WatchHints(st: ViewerService.State, vpn: Boolean) {
    if (vpn) {
        Text(
            stringResource(R.string.watch_vpn),
            color = Nightlight.Amber,
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    BatteryHint()
    Text(
        stringResource(if (st.muted) R.string.watch_muted else R.string.watch_lock_hint),
        color = Nightlight.Muted,
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Camera phone battery: a small battery glyph filled to the level, plus the percentage. */
@Composable
private fun BatteryPill(level: Int, charging: Boolean) {
    val low = level <= LOW_BATTERY && !charging
    val accent = if (low) Nightlight.Coral else Nightlight.Amber
    val spoken = stringResource(
        when {
            charging -> R.string.watch_battery_charging
            low -> R.string.watch_battery_low
            else -> R.string.watch_battery
        },
        level,
    )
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
        Text(stringResource(R.string.watch_battery_percent, level), color = if (low) Nightlight.Coral else Nightlight.Ink, style = MaterialTheme.typography.labelLarge)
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
        stringResource(R.string.watch_allow_unrestricted),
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

/**
 * Bar meter: bars light up in amber from the start as the sound level rises. [stacked] puts the
 * label above the bars, for the narrow landscape pane.
 */
@Composable
private fun SoundMeter(level: Float, stacked: Boolean = false) {
    val lit = (level * MeterShape.size).toInt()
    val label = @Composable {
        Text(stringResource(R.string.watch_sound), color = Nightlight.Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.widthIn(min = 48.dp))
    }
    val bars = @Composable { modifier: Modifier ->
        Row(
            modifier.height(40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (stacked) 2.dp else 3.dp),
        ) {
            MeterShape.forEachIndexed { i, h ->
                Box(
                    Modifier.weight(1f).height(h.dp)
                        .background(if (i < lit) Nightlight.Amber else Nightlight.Line, RoundedCornerShape(3.dp))
                )
            }
        }
    }
    if (stacked) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            label()
            bars(Modifier.fillMaxWidth())
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            label()
            bars(Modifier.weight(1f))
        }
    }
}

@Composable
private fun statusText(st: ViewerService.State): String = when (st.status) {
    Status.IDLE -> stringResource(R.string.status_not_connected)
    Status.CONNECTING -> stringResource(R.string.status_connecting)
    Status.SEARCHING -> st.message ?: stringResource(R.string.status_searching)
    Status.AUTHENTICATING -> stringResource(R.string.status_authenticating)
    Status.APPROVAL -> stringResource(R.string.status_approval)
    Status.NEGOTIATING -> stringResource(R.string.status_negotiating)
    Status.STREAMING -> ""
    Status.RECONNECTING -> st.message ?: stringResource(R.string.status_reconnecting)
    Status.ERROR -> st.message ?: stringResource(R.string.error)
}
