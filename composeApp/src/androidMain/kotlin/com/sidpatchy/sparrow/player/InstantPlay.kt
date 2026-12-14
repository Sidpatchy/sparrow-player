package com.sidpatchy.sparrow.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.widget.RemoteViews

internal const val MIX_ACTION = "com.sidpatchy.sparrow.player.PLAY_MIX"

internal fun mixIntent(context: Context, key: String) =
    Intent(context, MainActivity::class.java).setAction(MIX_ACTION)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .putExtra("mix", key)

private fun play(context: Context, key: String) = PendingIntent.getActivity(context, key.hashCode(),
    mixIntent(context, key), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

class PlayMixWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.mix_widget)
        views.setOnClickPendingIntent(R.id.instant, play(context, "default"))
        views.setOnClickPendingIntent(R.id.comfort, play(context, "comfort"))
        views.setOnClickPendingIntent(R.id.release_mix, play(context, "release"))
        manager.updateAppWidget(ids, views)
    }
}

class PlayMixTile : TileService() {
    override fun onClick() {
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(play(this, "default"))
        else @Suppress("DEPRECATION") startActivityAndCollapse(mixIntent(this, "default"))
    }
}
