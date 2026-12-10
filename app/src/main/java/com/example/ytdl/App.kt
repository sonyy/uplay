package com.example.ytdl

import android.app.Application
import com.example.ytdl.extractor.Extractor

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Extractor.init(this)
    }
}
