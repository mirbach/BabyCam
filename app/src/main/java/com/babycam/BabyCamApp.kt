package com.babycam

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.babycam.motion.ClipShare
import com.babycam.motion.ClipStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import com.babycam.motion.MotionPrefs
import com.babycam.pairing.PairingStore
import com.babycam.service.Notifications
import com.babycam.service.VpnWatcher
import com.babycam.update.UpdateInstaller

class BabyCamApp : Application() {
    override fun onCreate() {
        super.onCreate()
        L10n.init(this)
        PairingStore.init(this)
        MotionPrefs.init(this)
        ClipStore.init(this)
        shareRecordingsWhileOpen()
        Notifications.ensureChannel(this)
        // A downloaded update from before: show it as ready, or remove it once it is installed.
        UpdateInstaller.restore(this)
        VpnWatcher.start(this)
    }

    /**
     * While BabyCam is open on this phone, paired viewers can browse its recordings even when it is not in camera
     * mode. The server stops when the app goes to the background.
     */
    private fun shareRecordingsWhileOpen() {
        val foreground = MutableStateFlow(false)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { foreground.value = true }
            override fun onStop(owner: LifecycleOwner) { foreground.value = false }
        })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch {
            combine(foreground, MotionPrefs.config, ClipStore.clips, PairingStore.viewers) { fg, cfg, clips, viewers ->
                ClipShare.follow(this@BabyCamApp, fg, cfg, clips.size, viewers.size)
            }.collect {}
        }
    }
}
