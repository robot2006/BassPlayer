package com.bassplayer

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class BassPlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { id -> manager.updateAppWidget(id, buildViews(context)) }
    }

    companion object {
        fun updateAll(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, BassPlayerWidget::class.java))
                ids.forEach { id -> manager.updateAppWidget(id, buildViews(context)) }
            } catch (_: Exception) { }
        }

        private fun buildViews(context: Context): RemoteViews {
            val prefs = context.getSharedPreferences(SettingsStore.PREFS, Context.MODE_PRIVATE)
            val views = RemoteViews(context.packageName, R.layout.widget_player)
            views.setTextViewText(R.id.widgetTitle, prefs.getString("widget_title", "Bass Player")?.takeIf { it.isNotBlank() } ?: "Bass Player")
            views.setTextViewText(R.id.widgetArtist, prefs.getString("widget_artist", "").orEmpty())
            val playing = prefs.getBoolean("widget_playing", false)
            views.setImageViewResource(R.id.widgetPlay, if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            views.setOnClickPendingIntent(R.id.widgetRoot, activityIntent(context))
            views.setOnClickPendingIntent(R.id.widgetPrev, serviceIntent(context, PlaybackService.ACTION_PREV, 11))
            views.setOnClickPendingIntent(R.id.widgetPlay, serviceIntent(context, PlaybackService.ACTION_RESTORE_AND_TOGGLE, 12))
            views.setOnClickPendingIntent(R.id.widgetNext, serviceIntent(context, PlaybackService.ACTION_NEXT, 13))
            return views
        }

        private fun activityIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            return PendingIntent.getActivity(context, 10, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        private fun serviceIntent(context: Context, action: String, code: Int): PendingIntent {
            val intent = Intent(context, PlaybackService::class.java).setAction(action)
            return PendingIntent.getService(context, code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
