package com.babycam

import android.app.Application
import com.babycam.motion.ClipStore
import com.babycam.motion.MotionPrefs
import com.babycam.pairing.PairingStore
import com.babycam.service.Notifications
import com.babycam.service.VpnWatcher

class BabyCamApp : Application() {
    override fun onCreate() {
        super.onCreate()
        L10n.init(this)
        PairingStore.init(this)
        MotionPrefs.init(this)
        ClipStore.init(this)
        Notifications.ensureChannel(this)
        VpnWatcher.start(this)
    }
}
