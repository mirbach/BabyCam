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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.babycam.R
import com.babycam.rtc.Rtc
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSink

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
) {
    val ctx = LocalContext.current
    val renderer = remember {
        SurfaceViewRenderer(ctx).apply {
            init(Rtc.eglBase.eglBaseContext, null)
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            setEnableHardwareScaler(true)
            this.keepScreenOn = keepScreenOn
        }
    }
    androidx.compose.runtime.DisposableEffect(key) {
        attach(renderer)
        onDispose { runCatching { detach(renderer) } }
    }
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
