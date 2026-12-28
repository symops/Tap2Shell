package com.symo.tap2shell

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.getSystemService

/** Keeps the system from stopping the process while there are live connections. */
class SessionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService<NotificationManager>()!!.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, SessionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = app.sessions.activeCount
        // No host names in the notification: it is visible on the lock screen.
        ServiceCompat.startForeground(this, 1, NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(app.resources.getQuantityString(R.plurals.active, n, n)).setContentIntent(open).setOngoing(true)
            .addAction(0, app.getString(R.string.disconnect_all), stop).build(),
            if (android.os.Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        if (intent?.action == STOP) app.sessions.closeAll()
        if (app.sessions.activeCount == 0) stopSelf()
        return START_NOT_STICKY
    }
    private companion object { const val CHANNEL = "sessions"; const val STOP = "stop" }
}
