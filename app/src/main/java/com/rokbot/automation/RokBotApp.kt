package com.rokbot.automation

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.util.Log
import org.opencv.android.OpenCVLoader

class RokBotApp : Application() {
    companion object {
        const val CHANNEL_ID = "rok_bot_channel"
    }

    override fun onCreate() {
        super.onCreate()
        if (!OpenCVLoader.initLocal()) {
            Log.e("RokBotApp", "OpenCV initialization failed!")
        }
        val channel = NotificationChannel(
            CHANNEL_ID,
            "RoK Automation Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Фоновая работа бота и захват экрана"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}
