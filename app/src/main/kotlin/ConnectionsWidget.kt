package com.symo.tap2shell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.unit.dp
import androidx.glance.*
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.layout.*
import androidx.glance.text.*
import kotlinx.coroutines.launch

class ConnectionsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val list = app.dao.frequent(20)
        provideContent {
            GlanceTheme {
                Column(GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(16.dp).padding(12.dp)) {
                    Text("Tap2Shell", style = TextStyle(color = GlanceTheme.colors.primary, fontWeight = FontWeight.Bold))
                    if (list.isEmpty()) Text(app.getString(R.string.no_connections), style = TextStyle(color = GlanceTheme.colors.onSurface))
                    LazyColumn { items(list, { it.id }) { c ->
                        Text(c.title, maxLines = 1, style = TextStyle(color = GlanceTheme.colors.onSurface),
                            modifier = GlanceModifier.fillMaxWidth().padding(vertical = 10.dp).clickable(actionStartActivity(LaunchActivity.intent(context, c.id))))
                    } }
                }
            }
        }
    }
    companion object { fun refresh(c: Context) { app.scope.launch { runCatching { ConnectionsWidget().updateAll(c) } } } }
}
class ConnectionsWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget = ConnectionsWidget() }

/** Entry point for the widget and shortcuts; not exported. */
class LaunchActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        intent.data?.lastPathSegment?.toLongOrNull()?.let { MainActivity.pending.value = it }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish()
    }
    companion object { fun intent(c: Context, id: Long): Intent = Intent(c, LaunchActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse("tap2shell://connection/$id")) }
}
