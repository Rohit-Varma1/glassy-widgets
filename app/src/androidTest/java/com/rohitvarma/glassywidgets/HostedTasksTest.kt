package com.rohitvarma.glassywidgets

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.View
import android.widget.ListView
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

/**
 * Places a temporary personal agenda widget in a private widget host, the way a launcher does, to prove the
 * real list fills with rows. Needs `adb shell appwidget grantbind --package com.rohitvarma.glassywidgets`.
 */
@RunWith(AndroidJUnit4::class)
class HostedTasksTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun personalAgendaFillsInsideAWidgetHost() {
        val manager = AppWidgetManager.getInstance(context)
        val host = AppWidgetHost(context, 4242)
        val widthDp = 360
        val heightDp = 1100
        val id = host.allocateAppWidgetId()
        try {
            val options = Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, widthDp)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, widthDp)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, heightDp)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, heightDp)
            }
            assertTrue("bind not allowed", manager.bindAppWidgetIdIfAllowed(id, ComponentName(context, TasksWidget::class.java), options))
            lateinit var view: AppWidgetHostView
            instrumentation.runOnMainSync {
                host.startListening()
                view = host.createView(context, id, manager.getAppWidgetInfo(id))
                TasksWidget.refresh(context)
            }
            Thread.sleep(1500)
            var rows = 0
            instrumentation.runOnMainSync {
                val density = context.resources.displayMetrics.density
                val w = (widthDp * density).roundToInt()
                val h = (heightDp * density).roundToInt()
                repeat(2) {
                    view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, w, h)
                }
                rows = view.findViewById<ListView>(R.id.list)?.adapter?.count ?: -1
                val bitmap = createBitmap(w, h)
                view.draw(Canvas(bitmap))
                File(context.getExternalFilesDir("renders"), "tasks_hosted.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            android.util.Log.i("WidgetRender", "hosted tasks rows=$rows")
            assertTrue("agenda list is empty: $rows", rows > 0)
        } finally {
            instrumentation.runOnMainSync { host.stopListening() }
            host.deleteAppWidgetId(id)
        }
    }
}
