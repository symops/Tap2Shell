package com.symo.tap2shell

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService

/** Notifications about sessions that are not on the screen: a program calls the user or has finished. */
object Notices {
    const val SESSION = "session"
    private const val CHANNEL = "notices"
    private val manager get() = app.getSystemService<NotificationManager>()!!
    private fun number(s: LiveSession) = 100 + s.id.toInt()

    /** [text] may contain anything a server sends, so neither it nor the name of the host is shown on the lock screen. */
    fun show(s: LiveSession, title: Int, text: String = s.title) {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.notices), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(app, number(s), Intent(app, MainActivity::class.java).putExtra(SESSION, s.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun build() = NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_notify).setContentTitle(app.getString(title)).setContentIntent(open).setAutoCancel(true)
        manager.notify(number(s), build().setContentText(text).setSubText(s.title.takeIf { it != text }).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(build().build()).build())
    }
    fun clear(s: LiveSession) = manager.cancel(number(s))
}
