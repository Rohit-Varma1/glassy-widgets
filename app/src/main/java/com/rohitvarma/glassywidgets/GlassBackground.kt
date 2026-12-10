package com.rohitvarma.glassywidgets

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import kotlin.math.roundToInt
import kotlin.random.Random

/** Paints the widget's glass panel at its real size so the corners stay round when resized. */
internal object GlassBackground {
    fun render(widthPx: Int, heightPx: Int, density: Float, style: WidgetStyle, accent: Int): Bitmap? {
        if (style.glass == GlassStyle.CLEAR) return null
        val w = widthPx.coerceIn(16, 1600)
        val h = heightPx.coerceIn(16, 1600)
        val bitmap = createBitmap(w, h)
        val canvas = Canvas(bitmap)
        val inset = density * 0.5f
        val rect = RectF(inset, inset, w - inset, h - inset)
        val radius = (style.cornerDp * density).coerceAtMost(minOf(w, h) / 2f)
        val alpha = (style.opacity * 255).roundToInt().coerceIn(0, 255)

        val (top, bottom) = when (style.glass) {
            GlassStyle.SMOKED -> Color.rgb(36, 26, 34) to Color.rgb(10, 9, 13)
            // Frosted keeps white text legible by staying a pale veil rather than solid white.
            GlassStyle.FROSTED -> Color.rgb(170, 176, 190) to Color.rgb(96, 100, 112)
            GlassStyle.WALLPAPER -> ColorUtils.blendARGB(accent, Color.BLACK, 0.62f) to
                ColorUtils.blendARGB(accent, Color.BLACK, 0.86f)
            GlassStyle.CLEAR -> error("unreachable")
        }
        val bodyAlpha = if (style.glass == GlassStyle.FROSTED) (alpha * 0.62f).roundToInt() else alpha
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w * 0.6f, h.toFloat(),
                ColorUtils.setAlphaComponent(top, bodyAlpha),
                ColorUtils.setAlphaComponent(bottom, bodyAlpha),
                Shader.TileMode.CLAMP,
            )
        })

        // A faint wash of the accent from the top-left corner ties the panel to its highlights.
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w * 0.7f, h * 0.7f,
                ColorUtils.setAlphaComponent(accent, 26), Color.TRANSPARENT, Shader.TileMode.CLAMP,
            )
        })

        if (style.frost > 0f) drawFrost(canvas, rect, radius, style.frost, density)

        // Overhead sheen on the top half.
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h * 0.45f,
                Color.argb(30, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP,
            )
        })
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeWidth = density
            shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                Color.argb(70, 255, 255, 255), Color.argb(22, 255, 255, 255), Shader.TileMode.CLAMP,
            )
        })
        return bitmap
    }

    /** Milky veil plus a fixed fine grain, which is what makes glass look frosted. */
    private fun drawFrost(canvas: Canvas, rect: RectF, radius: Float, frost: Float, density: Float) {
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, rect.top, 0f, rect.bottom,
                Color.argb((frost * 70).roundToInt(), 255, 255, 255),
                Color.argb((frost * 30).roundToInt(), 255, 255, 255),
                Shader.TileMode.CLAMP,
            )
        })
        val save = canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) })
        val grain = Paint().apply { strokeWidth = density.coerceAtLeast(1f) }
        val random = Random(7)
        val count = (rect.width() * rect.height() / (density * density * 6f) * frost).roundToInt().coerceAtMost(40_000)
        val points = FloatArray(count * 2) { i ->
            if (i % 2 == 0) rect.left + random.nextFloat() * rect.width() else rect.top + random.nextFloat() * rect.height()
        }
        grain.color = Color.argb((frost * 40).roundToInt(), 255, 255, 255)
        canvas.drawPoints(points, 0, points.size / 2, grain)
        grain.color = Color.argb((frost * 30).roundToInt(), 0, 0, 0)
        canvas.drawPoints(points, points.size / 2, points.size / 2, grain)
        canvas.restoreToCount(save)
    }
}
