package com.babycam

import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import android.net.Uri
import com.babycam.motion.ClipStore
import com.babycam.pairing.PairingStore
import com.babycam.service.Notifications
import com.babycam.service.ViewerService
import com.babycam.ui.BabyCamTheme
import com.babycam.ui.CameraScreen
import com.babycam.ui.HomeScreen
import com.babycam.ui.LibraryScreen
import com.babycam.ui.LocalRecordingsScreen
import com.babycam.ui.RemoteRecordingsScreen
import com.babycam.ui.SettingsScreen
import com.babycam.ui.ScanScreen
import com.babycam.ui.ViewerListScreen
import com.babycam.ui.UpdateInstallHost
import com.babycam.ui.WatchScreen
import com.babycam.update.UpdateInstaller

/** AppCompat, so the in-app language (and right-to-left layout for Arabic) also works on Android 12. */
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) holdStartScreen()
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_MUSIC
        // Re-labels the notification channels after a language change.
        Notifications.ensureChannel(this)
        // The viewer was watching but its process was killed and not brought back: warn loudly.
        runCatching { ViewerService.warnIfKilled(this) }
        setContent {
            BabyCamTheme {
                BabyCamNav()
                UpdateInstallHost()
            }
        }
        // Opened from the "update ready, tap to install" notification.
        if (savedInstanceState == null) installIfAsked(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        installIfAsked(intent)
    }

    private fun installIfAsked(intent: Intent?) {
        if (intent?.getBooleanExtra(UpdateInstaller.EXTRA_INSTALL, false) != true) return
        intent.removeExtra(UpdateInstaller.EXTRA_INSTALL)
        UpdateInstaller.install(this)
    }

    /**
     * Android shows the start screen (the app icon on plum) until the first frame. On a fast phone that is only a
     * flash, so keep it up for [START_SCREEN_MS] after launch, then fade it out.
     */
    private fun holdStartScreen() {
        val until = SystemClock.uptimeMillis() + START_SCREEN_MS
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (SystemClock.uptimeMillis() < until) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
        splashScreen.setOnExitAnimationListener { view ->
            view.iconView?.animate()?.scaleX(1.12f)?.scaleY(1.12f)?.setDuration(START_FADE_MS)?.start()
            view.animate().alpha(0f).setDuration(START_FADE_MS).withEndAction { view.remove() }.start()
        }
    }

    private companion object {
        const val START_SCREEN_MS = 450L
        const val START_FADE_MS = 220L
    }
}

private const val ENTER_MS = 260
private const val EXIT_MS = 200

private object Routes {
    const val HOME = "home"
    const val CAMERA = "camera"
    const val VIEWER = "viewer"
    const val SCAN = "scan"
    const val WATCH = "watch"
    const val SETTINGS = "settings"
    const val RECORDINGS_LOCAL = "recordings_local"
    const val LIBRARY = "library"
    const val LIBRARY_CAMERA = "library/{cameraId}"
    fun library(cameraId: String) = "library/" + Uri.encode(cameraId)
}

@Composable
private fun BabyCamNav() {
    val nav = rememberNavController()
    val ctx = LocalContext.current
    // Short, gentle slides: forward comes in from the end side, back returns from the start side.
    val dir = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    NavHost(
        navController = nav,
        startDestination = Routes.HOME,
        enterTransition = {
            slideInHorizontally(tween(ENTER_MS, easing = EaseOut)) { dir * it / 8 } + fadeIn(tween(ENTER_MS, easing = EaseOut))
        },
        exitTransition = {
            slideOutHorizontally(tween(EXIT_MS, easing = EaseIn)) { -dir * it / 16 } + fadeOut(tween(EXIT_MS, easing = EaseIn))
        },
        popEnterTransition = {
            slideInHorizontally(tween(ENTER_MS, easing = EaseOut)) { -dir * it / 16 } + fadeIn(tween(ENTER_MS, easing = EaseOut))
        },
        popExitTransition = {
            slideOutHorizontally(tween(EXIT_MS, easing = EaseIn)) { dir * it / 8 } + fadeOut(tween(EXIT_MS, easing = EaseIn))
        },
    ) {
        composable(Routes.HOME) {
            HomeScreen(
                onCamera = { nav.navigate(Routes.CAMERA) },
                onViewer = { nav.navigate(Routes.VIEWER) },
                onOpenWatch = { nav.navigate(Routes.WATCH) },
                onSettings = { nav.navigate(Routes.SETTINGS) },
                onLibrary = {
                    // With one camera and nothing recorded here, go straight to that camera's recordings.
                    val cameras = PairingStore.cameras.value
                    if (cameras.size == 1 && ClipStore.clips.value.isEmpty()) nav.navigate(Routes.library(cameras[0].id))
                    else nav.navigate(Routes.LIBRARY)
                },
            )
        }
        composable(Routes.LIBRARY) {
            LibraryScreen(
                onBack = { nav.popBackStack() },
                onCamera = { nav.navigate(Routes.library(it)) },
                onLocal = { nav.navigate(Routes.RECORDINGS_LOCAL) },
            )
        }
        composable(Routes.LIBRARY_CAMERA) { entry ->
            val id = entry.arguments?.getString("cameraId").orEmpty()
            RemoteRecordingsScreen(cameraId = id, onBack = { nav.popBackStack() })
        }
        composable(Routes.CAMERA) {
            CameraScreen(onBack = { nav.popBackStack() }, onSettings = { nav.navigate(Routes.SETTINGS) })
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { nav.popBackStack() },
                onLocalRecordings = { nav.navigate(Routes.RECORDINGS_LOCAL) },
                onRemoteRecordings = {
                    ViewerService.state.value.cameraId?.let { nav.navigate(Routes.library(it)) }
                },
            )
        }
        composable(Routes.RECORDINGS_LOCAL) {
            LocalRecordingsScreen(onBack = { nav.popBackStack() })
        }
        composable(Routes.VIEWER) {
            ViewerListScreen(
                onBack = { nav.popBackStack() },
                onScan = { nav.navigate(Routes.SCAN) },
                onWatch = { id ->
                    ViewerService.watch(ctx, id)
                    nav.navigate(Routes.WATCH)
                },
            )
        }
        composable(Routes.SCAN) {
            ScanScreen(
                onBack = { nav.popBackStack() },
                onPayload = { raw ->
                    ViewerService.pair(ctx, raw)
                    nav.navigate(Routes.WATCH) { popUpTo(Routes.SCAN) { inclusive = true } }
                },
            )
        }
        composable(Routes.WATCH) {
            WatchScreen(onSettings = { nav.navigate(Routes.SETTINGS) }, onClose = {
                ViewerService.stop(ctx)
                if (!nav.popBackStack(Routes.VIEWER, inclusive = false)) {
                    nav.popBackStack()
                    nav.navigate(Routes.VIEWER)
                }
            })
        }
    }
}
