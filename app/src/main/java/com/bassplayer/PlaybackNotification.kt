package com.bassplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import android.support.v4.media.session.MediaSessionCompat

/** Notification construction extracted from PlaybackService. */
class PlaybackNotification(private val context: Context) {
    fun createChannel(english: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            if (english) "Playback" else "Lejátszás",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = if (english) "Bass Player playback controls" else "Bass Player lejátszó vezérlői"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    fun build(
        song: Song?,
        playing: Boolean,
        english: Boolean,
        art: Bitmap?,
        session: MediaSessionCompat?,
        actionIntent: (String, Int) -> PendingIntent
    ): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(song?.title ?: "Bass Player")
            .setContentText(song?.artist ?: "")
            .setContentIntent(openAppIntent())
            .setDeleteIntent(actionIntent(PlaybackService.ACTION_STOP, 4))
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(playing)
            .setColor(0xFF1DB954.toInt())
            .addAction(R.drawable.ic_prev, if (english) "Previous" else "Előző", actionIntent(PlaybackService.ACTION_PREV, 1))
            .addAction(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                if (english) { if (playing) "Pause" else "Play" } else { if (playing) "Szünet" else "Lejátszás" },
                actionIntent(PlaybackService.ACTION_TOGGLE, 2)
            )
            .addAction(R.drawable.ic_next, if (english) "Next" else "Következő", actionIntent(PlaybackService.ACTION_NEXT, 3))
        art?.let { builder.setLargeIcon(it) }
        session?.let {
            builder.setStyle(MediaStyle().setMediaSession(it.sessionToken).setShowActionsInCompactView(0, 1, 2))
        }
        return builder.build()
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        const val CHANNEL_ID = "bass_player_playback"
        const val NOTIFICATION_ID = 1001
    }
}
