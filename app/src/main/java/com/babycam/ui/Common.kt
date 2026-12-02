package com.babycam.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.babycam.R
import com.babycam.rtc.Rtc
import com.babycam.rtc.TextureVideoView
import org.webrtc.VideoSink

/** True when the window is wider than it is tall: a phone on its side, or a tablet in landscape. */
@Composable
fun isLandscape(): Boolean {
    val cfg = LocalConfiguration.current
    return cfg.screenWidthDp > cfg.screenHeightDp
}

/** Widest a column of cards and text gets; on a wide screen anything wider reads as stretched. */
val ReadableWidth = 640.dp

/**
 * Side padding that keeps content at most [maxContent] wide and centred, but never less than [min].
 * On a phone held upright this is just [min].
 */
@Composable
fun readableSidePadding(min: Dp = 18.dp, maxContent: Dp = ReadableWidth): Dp {
    val width = LocalConfiguration.current.screenWidthDp.dp
    return maxOf(min, (width - maxContent) / 2)
}

/**
 * The body of a Scaffold: its padding, plus room for a camera cutout at the side when the phone is
 * on its side, which the Scaffold leaves out.
 */
@Composable
fun Modifier.scaffoldBody(pad: PaddingValues): Modifier =
    padding(pad).consumeWindowInsets(pad)
        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))

/** Requests [permissions] and shows [content] once all are granted. */
@Composable
fun PermissionGate(permissions: List<String>, rationale: String, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    fun allGranted() = permissions.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    var granted by remember { mutableStateOf(allGranted()) }
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = allGranted()
        asked = true
    }
    LaunchedEffect(Unit) {
        if (!granted) launcher.launch(permissions.toTypedArray())
    }
    if (granted) {
        content()
    } else {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                rationale,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            BigButton(stringResource(R.string.grant_permissions), onClick = { launcher.launch(permissions.toTypedArray()) })
            if (asked) {
                TextButton(onClick = {
                    ctx.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text(stringResource(R.string.open_app_settings)) }
            }
        }
    }
}

/**
 * WebRTC video surface. [attach]/[detach] connect it to a track or proxy sink;
 * they are re-run whenever [key] changes.
 */
@Composable
fun RtcVideo(
    modifier: Modifier,
    key: Any?,
    attach: (VideoSink) -> Unit,
    detach: (VideoSink) -> Unit,
    keepScreenOn: Boolean = false,
    onFrameSize: ((width: Int, height: Int) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    // A TextureView, so the picture slides and fades with the screen during transitions.
    val renderer = remember {
        TextureVideoView(ctx).apply {
            init(Rtc.eglBase.eglBaseContext)
            this.keepScreenOn = keepScreenOn
        }
    }
    androidx.compose.runtime.DisposableEffect(key) {
        attach(renderer)
        onDispose { runCatching { detach(renderer) } }
    }
    renderer.onFrameSize = onFrameSize
    AndroidView(factory = { renderer }, modifier = modifier, onRelease = { it.release() })
}

/**
 * Keeps this screen out of screenshots, screen recordings, casting and the Recents thumbnail while
 * it is shown, e.g. a pairing QR code or the live picture of the baby.
 */
@Composable
fun SecureWindow() {
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        val w = activity?.window
        SecureCount.acquire(w)
        onDispose { SecureCount.release(w) }
    }
}

/** Counts screens asking for FLAG_SECURE, so one leaving during a transition cannot clear another's. */
private object SecureCount {
    private var count = 0

    fun acquire(w: Window?) {
        w ?: return
        if (count++ == 0) w.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun release(w: Window?) {
        w ?: return
        if (--count <= 0) {
            count = 0
            w.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}
