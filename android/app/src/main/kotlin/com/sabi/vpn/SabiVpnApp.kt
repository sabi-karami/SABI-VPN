package com.sabi.vpn

import android.app.Application
import com.sabi.vpn.data.SabiVpnCore

/**
 * Tells the core where its folders are before anything can ask for a list,
 * and holds the one [SabiVpnCore] every screen reads. The service announces
 * the folders too, because either may be the first thing alive.
 */
class SabiVpnApp : Application() {

    lateinit var core: SabiVpnCore
        private set

    override fun onCreate() {
        super.onCreate()
        Device.read(this)
        Journal.open(this)
        AppFiles.announce(this)
        core = SabiVpnCore(this)
        Providers.lendAccounts(this, core::providerOn)
        SabiVpnWidget.follow(this, core)
        if (Device.tv) BootReceiver.Waking.follow(this)
        QuickActivity.offer(this)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        SabiVpnWidget.refit(this, core)
    }
}
