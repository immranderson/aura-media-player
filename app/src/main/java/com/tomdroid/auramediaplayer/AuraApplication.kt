package com.tomdroid.auramediaplayer

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class AuraApplication : Application() {
    @javax.inject.Inject lateinit var downloads: com.tomdroid.auramediaplayer.macmedia.MacDownloadQueue

    override fun onCreate() {
        super.onCreate()
        downloads.start()
    }
}
