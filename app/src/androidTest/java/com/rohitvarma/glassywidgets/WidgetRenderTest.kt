package com.rohitvarma.glassywidgets

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

/**
 * Draws both widgets from the phone's real calendars into PNGs under the app's external files
 * folder, so their look can be checked without placing them or unlocking the phone.
 */
@RunWith(AndroidJUnit4::class)
class WidgetRenderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun renderBothWidgets() {
        val sizes = listOf(
            Triple("month", 360f, 340f),
            Triple("month_small", 300f, 220f),
            Triple("agenda", 360f, 340f),
            Triple("tasks", 360f, 340f),
            // Roughly the GestureControl panel's slot for a list widget.
            Triple("tasks_panel", 365f, 190f),
            Triple("agenda_panel", 365f, 190f),
        )
        instrumentation.runOnMainSync {
            for ((name, w, h) in sizes) {
                val style = WidgetStyle()
                val views = when {
                    name.startsWith("month") -> MonthWidget.buildViews(context, 0, style, w, h)
                    name.startsWith("tasks") -> TasksWidget.buildViews(context, 0, style, w, h, preview = true)
                    name.startsWith("agenda") -> AgendaWidget.buildViews(context, 0, style, w, h, preview = true)
                    else -> AgendaWidget.buildViews(context, 0, style, w, h, preview = true)
                }
                save(name, views.apply(context, FrameLayout(context)), w, h, backdrop = true)
                // The bare widget, as used for the widget picker's picture.
                save("${name}_clean", views.apply(context, FrameLayout(context)), w, h, backdrop = false)
            }
        }
    }

    private fun save(name: String, view: View, widthDp: Float, heightDp: Float, backdrop: Boolean) {
        val density = context.resources.displayMetrics.density
        val pad = if (backdrop) (24 * density).roundToInt() else 0
        val w = (widthDp * density).roundToInt()
        val h = (heightDp * density).roundToInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        // A second pass lets the agenda list create its rows once it knows its size.
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val bitmap = createBitmap(w + pad * 2, h + pad * 2)
        val canvas = Canvas(bitmap)
        // A dark red backdrop standing in for the wallpaper.
        if (backdrop) canvas.drawPaint(Paint().apply {
            shader = LinearGradient(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), 0xFF2A0610.toInt(), 0xFF050507.toInt(), Shader.TileMode.CLAMP)
        })
        canvas.translate(pad.toFloat(), pad.toFloat())
        view.draw(canvas)
        val dir = context.getExternalFilesDir("renders")!!
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
