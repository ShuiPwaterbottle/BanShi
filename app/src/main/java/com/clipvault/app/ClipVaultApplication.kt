package com.clipvault.app

import android.app.Application
import com.clipvault.app.di.AppContainer

class ClipVaultApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
