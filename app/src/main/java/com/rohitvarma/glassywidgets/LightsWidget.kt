package com.rohitvarma.glassywidgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.widget.RemoteViews
import com.rohitvarma.glassywidgets.lights.GoveeApi
import com.rohitvarma.glassywidgets.lights.GoveeGateway
import com.rohitvarma.glassywidgets.lights.LightMode
import com.rohitvarma.glassywidgets.lights.LightsDimmer
import com.rohitvarma.glassywidgets.lights.LightsEngine
import com.rohitvarma.glassywidgets.lights.LightsRenderer
import com.rohitvarma.glassywidgets.lights.LightsScene
import com.rohitvarma.glassywidgets.lights.LightsStore
import java.util.concurrent.Executors

/**
 * Govee lights room by room. A tap shows on the widget at once and is then sent to Govee; the
 * widget re-reads the lights every half hour and when its title is tapped, since Govee has no way
 * to tell it about changes made elsewhere.
 */
class LightsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, manager, ids)
        inBackground { engine(context).refresh() }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle?) {
        render(context, manager, intArrayOf(id))
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        WidgetStyleStore.delete(context, ids)
        LightsStore(context).forget(ids)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TAP) return super.onReceive(context, intent)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val parts = intent.getStringExtra(EXTRA_ACTION).orEmpty().split('|', limit = 3)
        val engine = engine(context)
        when (parts[0]) {
            "select" -> {
                LightsStore(context).selectRoom(id, parts[1])
                refresh(context)
            }
            "set" -> {
                val mode = LightMode.entries.firstOrNull { it.name == parts[1] } ?: return
                engine.begin(parts[2], mode)?.let { change -> inBackground { engine.send(change) } }
            }
            "toggle" -> engine.beginToggle(parts[1])?.let { change -> inBackground { engine.send(change) } }
            "step" -> engine.beginStep(parts[1])?.let { change -> inBackground { engine.send(change) } }
            "bright" -> engine.beginBrightness(parts[2], parts[1].toIntOrNull() ?: return)?.let { change -> inBackground { engine.send(change) } }
            "page" -> {
                LightsStore(context).openPage(id, parts[1])
                refresh(context)
            }
            LightsRenderer.ACTION_BACK -> {
                LightsStore(context).openPage(id, null)
                refresh(context)
            }
            LightsRenderer.ACTION_ALL_OFF -> engine.begin(null, LightMode.OFF)?.let { change -> inBackground { engine.send(change) } }
            LightsRenderer.ACTION_REFRESH -> inBackground { engine.refresh() }
        }
    }

    /** Keeps the app alive until the Govee calls are done; taps are sent in the order they were made. */
    private fun inBackground(work: () -> Unit) {
        val pending = goAsync()
        WORKER.execute {
            try {
                work()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val ACTION_TAP = "com.rohitvarma.glassywidgets.action.LIGHTS_TAP"
        private const val EXTRA_ACTION = "lights_action"
        private val WORKER = Executors.newSingleThreadExecutor()

        /** Replaced by a stand-in in tests. */
        @Volatile
        internal var gateway: GoveeGateway = GoveeApi()

        internal fun engine(context: Context): LightsEngine {
            val app = context.applicationContext
            return LightsEngine(LightsStore(app), gateway) { refresh(app) }
        }

        /** A lights widget that was never customized starts on wallpaper-tinted glass, as in its drafts. */
        internal fun styleOf(context: Context, widgetId: Int): WidgetStyle =
            if (WidgetStyleStore.has(context, widgetId)) WidgetStyleStore.load(context, widgetId) else defaultStyle()

        internal fun defaultStyle() = WidgetStyle(glass = GlassStyle.WALLPAPER, opacity = 0.78f, frost = 0f)

        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, LightsWidget::class.java))
            if (ids.isNotEmpty()) render(context, manager, ids)
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            for (id in ids) {
                val (widthDp, heightDp) = WidgetSize.of(manager, id)
                manager.updateAppWidget(id, buildViews(context, id, styleOf(context, id), widthDp, heightDp))
            }
        }

        internal fun scene(context: Context, widgetId: Int, style: WidgetStyle): LightsScene {
            val store = LightsStore(context)
            val rooms = LightsEngine(store, gateway).statuses()
            return LightsScene(
                design = style.lightsDesign,
                title = style.lightsTitle.ifBlank { "Lights" },
                rooms = rooms,
                selected = store.selectedRoom(widgetId),
                message = store.message,
                dimmer = style.lightsDimmer,
                // The page is only reachable in Room page; a leftover from another choice is ignored.
                page = store.pageRoom(widgetId).takeIf { style.lightsDimmer == LightsDimmer.PAGE },
                setup = when {
                    store.key.isNullOrBlank() -> "Add your Govee key to control your lights. Tap to set up."
                    store.devices.isEmpty() -> store.message ?: "No lights loaded yet. Tap to load them."
                    rooms.isEmpty() -> "Every light is hidden. Tap to choose rooms."
                    else -> null
                },
            )
        }

        internal fun buildViews(context: Context, widgetId: Int, style: WidgetStyle, widthDp: Float, heightDp: Float): RemoteViews {
            val density = context.resources.displayMetrics.density
            val (art, hits) = LightsRenderer.render(scene(context, widgetId, style), widthDp, heightDp, density, style, style.accentColor(context))
            return RemoteViews(context.packageName, R.layout.widget_lights).apply {
                setImageViewBitmap(R.id.lights_art, art)
                removeAllViews(R.id.lights_hits)
                for (hit in hits) {
                    val area = RemoteViews(context.packageName, R.layout.light_hit)
                    area.setViewLayoutWidth(R.id.hit, hit.rect.width(), TypedValue.COMPLEX_UNIT_DIP)
                    area.setViewLayoutHeight(R.id.hit, hit.rect.height(), TypedValue.COMPLEX_UNIT_DIP)
                    area.setViewLayoutMargin(R.id.hit, RemoteViews.MARGIN_LEFT, hit.rect.left, TypedValue.COMPLEX_UNIT_DIP)
                    area.setViewLayoutMargin(R.id.hit, RemoteViews.MARGIN_TOP, hit.rect.top, TypedValue.COMPLEX_UNIT_DIP)
                    area.setContentDescription(R.id.hit, hit.label)
                    area.setOnClickPendingIntent(R.id.hit, tapIntent(context, widgetId, hit.action))
                    addView(R.id.lights_hits, area)
                }
            }
        }

        private fun tapIntent(context: Context, widgetId: Int, action: String): PendingIntent {
            // The address only keeps one button's intent apart from another's.
            val data = Uri.parse("glassylights://w$widgetId/" + Uri.encode(action))
            if (action == LightsRenderer.ACTION_SETTINGS) {
                return PendingIntent.getActivity(
                    context, widgetId,
                    Intent(context, WidgetSettingsActivity::class.java).setData(data).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
            return PendingIntent.getBroadcast(
                context, widgetId,
                Intent(context, LightsWidget::class.java).setAction(ACTION_TAP).setData(data)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId).putExtra(EXTRA_ACTION, action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
