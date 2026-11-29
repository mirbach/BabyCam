package com.babycam

import android.app.Application
import com.babycam.pairing.PairingStore
import com.babycam.service.Notifications

class BabyCamApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PairingStore.init(this)
        Notifications.ensureChannel(this)
    }
}
