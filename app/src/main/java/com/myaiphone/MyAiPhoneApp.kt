package com.myaiphone

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.data.local.AppDatabase

class MyAiPhoneApp : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        Prefs.init(this)
        Prefs.applyTheme()
        Prefs.applyAppLanguage()
        ServiceLocator.init(this)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return

        val floating = NotificationChannel(
            CHANNEL_FLOATING,
            getString(R.string.notification_channel_floating),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_floating_body)
            setShowBadge(false)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
        }
        nm.createNotificationChannel(floating)

        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            getString(R.string.app_name),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        nm.createNotificationChannel(alerts)
    }

    companion object {
        const val CHANNEL_FLOATING = "floating_assistant"
        const val CHANNEL_ALERTS = "assistant_alerts"

        lateinit var instance: MyAiPhoneApp
            private set
    }
}
