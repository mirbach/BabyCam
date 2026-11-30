package com.babycam

import android.media.AudioManager
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.babycam.service.Notifications
import com.babycam.service.ViewerService
import com.babycam.ui.BabyCamTheme
import com.babycam.ui.CameraScreen
import com.babycam.ui.HomeScreen
import com.babycam.ui.LocalRecordingsScreen
import com.babycam.ui.RemoteRecordingsScreen
import com.babycam.ui.SettingsScreen
import com.babycam.ui.ScanScreen
import com.babycam.ui.ViewerListScreen
import com.babycam.ui.WatchScreen

/** AppCompat, so the in-app language (and right-to-left layout for Arabic) also works on Android 12. */
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_MUSIC
        // Re-labels the notification channels after a language change.
        Notifications.ensureChannel(this)
        // The viewer was watching but its process was killed and not brought back: warn loudly.
        runCatching { ViewerService.warnIfKilled(this) }
        setContent {
            BabyCamTheme { BabyCamNav() }
        }
    }
}

private object Routes {
    const val HOME = "home"
    const val CAMERA = "camera"
    const val VIEWER = "viewer"
    const val SCAN = "scan"
    const val WATCH = "watch"
    const val SETTINGS = "settings"
    const val RECORDINGS_LOCAL = "recordings_local"
    const val RECORDINGS_REMOTE = "recordings_remote"
}

@Composable
private fun BabyCamNav() {
    val nav = rememberNavController()
    val ctx = LocalContext.current
    NavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                onCamera = { nav.navigate(Routes.CAMERA) },
                onViewer = { nav.navigate(Routes.VIEWER) },
                onOpenWatch = { nav.navigate(Routes.WATCH) },
                onSettings = { nav.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.CAMERA) {
            CameraScreen(onBack = { nav.popBackStack() }, onSettings = { nav.navigate(Routes.SETTINGS) })
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { nav.popBackStack() },
                onLocalRecordings = { nav.navigate(Routes.RECORDINGS_LOCAL) },
                onRemoteRecordings = { nav.navigate(Routes.RECORDINGS_REMOTE) },
            )
        }
        composable(Routes.RECORDINGS_LOCAL) {
            LocalRecordingsScreen(onBack = { nav.popBackStack() })
        }
        composable(Routes.RECORDINGS_REMOTE) {
            RemoteRecordingsScreen(onBack = { nav.popBackStack() })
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
