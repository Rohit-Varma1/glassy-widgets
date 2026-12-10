package com.rohitvarma.glassywidgets.lights

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import com.rohitvarma.glassywidgets.GlassBackground
import com.rohitvarma.glassywidgets.GlassStyle
import com.rohitvarma.glassywidgets.WidgetStyle
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class LightsDesign(val label: String) {
    ROWS("Rows"),
    TILES("Glow tiles"),
    HOUSE("Night house"),
}

/** How a room's brightness is changed from the widget. */
internal enum class LightsDimmer(val label: String, val detail: String) {
    TAP("Tap again", "Tap the colour that is lit to step 100 → 60 → 30 → 10 and back to 100."),
    BAR("Level bar", "A five-step bar per room; tap a step to jump there."),
    PAGE("Room page", "Tap a room's name or its sun button for a ten-step dimmer."),
}

/** A tappable area, in dp from the widget's top-left corner. */
internal data class LightsHit(val rect: RectF, val action: String, val label: String)

internal class LightsScene(
    val design: LightsDesign,
    val title: String,
    val rooms: List<RoomStatus>,
    /** Night house: the room its buttons act on. */
    val selected: String? = null,
    /** A problem, shown in place of the title. */
    val message: String? = null,
    /** Shown instead of the rooms when there is nothing to control yet. */
    val setup: String? = null,
    val dimmer: LightsDimmer = LightsDimmer.TAP,
    /** Room page: the room whose dimmer is open, or null for all rooms. */
    val page: String? = null,
)

/**
 * Draws the whole lights widget as one picture, since glows and lit windows are beyond what widget
 * views can do, and reports where its buttons are so invisible tap areas can be laid over it.
 * Everything is drawn in dp on a canvas scaled by the screen density.
 */
internal object LightsRenderer {
    const val ACTION_ALL_OFF = "alloff"
    const val ACTION_REFRESH = "refresh"
    const val ACTION_SETTINGS = "settings"
    fun setAction(room: String, mode: LightMode) = "set|${mode.name}|$room"
    fun toggleAction(room: String) = "toggle|$room"
    fun selectAction(room: String) = "select|$room"
    const val ACTION_BACK = "back"
    fun stepAction(room: String) = "step|$room"
    fun brightAction(room: String, level: Int) = "bright|$level|$room"
    fun pageAction(room: String) = "page|$room"
    val BAR_LEVELS = listOf(10, 25, 50, 75, 100)

    private fun RoomStatus.isOn() = mode != LightMode.OFF && label != "Not known yet"

    /** How strongly to draw a room's light: full at 100%, still clearly lit at 10%. */
    private fun RoomStatus.glow(): Float = if (!isOn()) 0f else 0.3f + 0.7f * (brightness ?: 100) / 100f

    private fun RoomStatus.levelLabel() = if (isOn() && brightness != null) "$label · $brightness%" else label

    private fun Int.dimmed(factor: Float) = ColorUtils.setAlphaComponent(this, (Color.alpha(this) * factor).roundToInt().coerceIn(0, 255))

    private val MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private const val INK = 0xFF17122A.toInt()
    private const val DIM_TEXT = 0xFF8D87A6.toInt()

    fun render(scene: LightsScene, widthDp: Float, heightDp: Float, density: Float, style: WidgetStyle, accent: Int): Pair<Bitmap, List<LightsHit>> {
        val wPx = (widthDp * density).roundToInt().coerceIn(16, 1600)
        val hPx = (heightDp * density).roundToInt().coerceIn(16, 1600)
        val bitmap = GlassBackground.render(wPx, hPx, density, style, accent) ?: createBitmap(wPx, hPx)
        val canvas = Canvas(bitmap)
        canvas.scale(density, density)
        val w = wPx / density
        val h = hPx / density
        val hits = mutableListOf<LightsHit>()
        // Keep glows and washes inside the glass's round corners.
        val corner = if (style.glass == GlassStyle.CLEAR) 0f else style.cornerDp.coerceAtMost(min(w, h) / 2f)
        canvas.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, w, h), corner, corner, Path.Direction.CW) })

        val compact = h < 230f
        val header = if (compact) 36f else 48f
        val paged = scene.rooms.firstOrNull { it.name == scene.page }.takeIf { scene.setup == null }
        val top = drawHeader(canvas, scene, paged?.name ?: scene.title, w, header, hits)
        if (paged != null) {
            drawPage(canvas, paged, w, h, top, compact, hits)
            return bitmap to hits
        }
        if (scene.setup != null || scene.rooms.isEmpty()) {
            val text = scene.setup ?: "No lights in any room yet. Tap to choose."
            val paint = text(15f, Color.WHITE, MEDIUM).apply { textAlign = Paint.Align.CENTER }
            val lines = wrap(text, paint, w - 40f)
            var y = top + (h - top) / 2f - (lines.size - 1) * 10f
            for (line in lines) {
                canvas.drawText(line, w / 2f, y, paint)
                y += 21f
            }
            hits.clear()
            hits += LightsHit(RectF(0f, 0f, w, h), ACTION_SETTINGS, text)
            return bitmap to hits
        }
        when (scene.design) {
            LightsDesign.ROWS -> drawRows(canvas, scene, w, h, top, hits)
            LightsDesign.TILES -> drawTiles(canvas, scene, w, h, top, hits)
            LightsDesign.HOUSE -> drawHouse(canvas, scene, w, h, top, compact, hits)
        }
        return bitmap to hits
    }

    private fun drawHeader(canvas: Canvas, scene: LightsScene, title: String, w: Float, header: Float, hits: MutableList<LightsHit>): Float {
        val centre = if (header < 40f) header / 2f + 3f else 14f + 14f
        val pill = text(12f, Color.WHITE, MEDIUM)
        val pillW = pill.measureText("All off") + 24f
        val pillRect = RectF(w - 14f - pillW, centre - 14f, w - 14f, centre + 14f)
        val showPill = scene.setup == null && scene.rooms.isNotEmpty()
        if (showPill) {
            canvas.drawRoundRect(pillRect, 14f, 14f, fill(Color.argb(31, 255, 255, 255)))
            canvas.drawText("All off", pillRect.left + 12f, centre + 4.2f, pill)
            hits += LightsHit(RectF(pillRect.left - 8f, 0f, w, header), ACTION_ALL_OFF, "All lights off")
        }
        val room = (if (showPill) pillRect.left - 10f else w - 18f) - 18f
        val paint = if (scene.message != null) text(12.5f, 0xFFFFC46B.toInt(), MEDIUM)
        else text(13f, 0xFFD9D2F3.toInt(), MEDIUM).apply { letterSpacing = 0.08f }
        val shown = scene.message ?: title.uppercase()
        canvas.drawText(TextUtils.ellipsize(shown, paint, room, TextUtils.TruncateAt.END).toString(), 18f, centre + 4.6f, paint)
        hits += LightsHit(RectF(0f, 0f, 18f + room, header), ACTION_REFRESH, "Check the lights again")
        return header
    }

    // ---- Rows: one line per room, four round buttons ----

    private fun drawRows(canvas: Canvas, scene: LightsScene, w: Float, h: Float, top: Float, hits: MutableList<LightsHit>) {
        val n = scene.rooms.size
        val rowH = ((h - top - 6f) / n).coerceAtMost(84f)
        val d = min(38f, rowH - 8f).coerceAtLeast(18f)
        val gap = if (w < 330f) 6f else 10f
        val buttonsW = 4 * d + 3 * gap
        val buttonsLeft = w - 14f - buttonsW
        scene.rooms.forEachIndexed { i, room ->
            val y = top + i * rowH
            val on = room.isOn()
            val k = room.glow()
            if (i > 0) canvas.drawRect(0f, y, w, y + 1f, fill(Color.argb(18, 255, 255, 255)))
            if (on) {
                canvas.drawRect(0f, y, w * 0.55f, y + rowH, Paint().apply {
                    shader = LinearGradient(0f, 0f, w * 0.55f, 0f, ColorUtils.setAlphaComponent(room.color, (77 * k).roundToInt()), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                })
            }
            val cy = y + rowH / 2f
            val lampColor = if (on) room.color else LightMode.OFF.color
            canvas.drawCircle(24f, cy, 6f, fill(lampColor).apply { if (on) setShadowLayer(9f, 0f, 0f, ColorUtils.setAlphaComponent(room.color, (204 * k).roundToInt())) })
            // Where "tap the lit colour again" steps the brightness: always in Tap again, and wherever a bar has no room.
            var steps = scene.dimmer == LightsDimmer.TAP

            val nameLeft = 40f
            val nameRoom = buttonsLeft - 8f - nameLeft
            val twoLines = rowH >= 44f
            val name = fitted(room.name, 17f.coerceAtMost(rowH * 0.36f).coerceAtLeast(13f), 11f, Color.WHITE, BOLD, nameRoom)
            val paging = scene.dimmer == LightsDimmer.PAGE
            if (twoLines) {
                canvas.drawText(clip(room.name, name, nameRoom), nameLeft, cy - 1f, name)
                if (scene.dimmer == LightsDimmer.BAR && nameRoom >= 100f) {
                    drawBar(canvas, room, nameLeft, cy + 11f, 17f, 3f, nameRoom, cy + 1f, y + rowH, hits)
                } else {
                    if (scene.dimmer == LightsDimmer.BAR) steps = true
                    val status = text(12f, if (on) room.color else DIM_TEXT, MEDIUM)
                    canvas.drawText(clip(room.levelLabel() + if (paging) " ›" else "", status, nameRoom), nameLeft, cy + 15f, status)
                }
            } else {
                val shownName = clip(room.name, name, nameRoom)
                canvas.drawText(shownName, nameLeft, cy + name.textSize * 0.36f, name)
                if (scene.dimmer == LightsDimmer.BAR) {
                    // Short rows: the bar sits beside the name when there is room for it.
                    val barLeft = nameLeft + name.measureText(shownName) + 10f
                    if (buttonsLeft - 8f - barLeft >= 5 * 14f + 4 * 3f) drawBar(canvas, room, barLeft, cy, 14f, 3f, 5 * 14f + 4 * 3f, y, y + rowH, hits)
                    else steps = true
                }
            }
            if (paging) hits += LightsHit(RectF(0f, y, buttonsLeft - 4f, y + rowH), pageAction(room.name), "${room.name} brightness")

            LightMode.entries.forEachIndexed { b, mode ->
                val cx = buttonsLeft + b * (d + gap) + d / 2f
                val active = room.mode == mode
                val ring = if (mode == LightMode.OFF) 0xFF8F89A8.toInt() else mode.color
                val stepping = steps && active && mode != LightMode.OFF
                if (stepping) {
                    // The ring is an arc as long as the brightness.
                    canvas.drawCircle(cx, cy, d / 2f, fill(0xFF2B2540.toInt()).apply { setShadowLayer(9f, 0f, 0f, ColorUtils.setAlphaComponent(mode.color, 200)) })
                    canvas.drawCircle(cx, cy, d / 2f, fill(Color.argb(41, 255, 255, 255)))
                    levelArc(canvas, cx, cy, d / 2f - 1.5f, 3f, ring, Color.argb(46, 255, 255, 255), room.brightness ?: 100)
                } else if (active) {
                    canvas.drawCircle(cx, cy, d / 2f, fill(ring).apply { setShadowLayer(if (mode == LightMode.OFF) 0f else 9f, 0f, 0f, ColorUtils.setAlphaComponent(mode.color, 230)) })
                    canvas.drawCircle(cx, cy, d / 2f - 2f, fill(0xFF2B2540.toInt()))
                    canvas.drawCircle(cx, cy, d / 2f - 2f, fill(Color.argb(41, 255, 255, 255)))
                } else {
                    canvas.drawCircle(cx, cy, d / 2f, fill(Color.argb(20, 255, 255, 255)))
                }
                if (mode == LightMode.OFF) powerIcon(canvas, cx, cy, d * 0.26f, 0xFFCFC8E6.toInt())
                else canvas.drawCircle(cx, cy, d * 0.26f, fill(ColorUtils.setAlphaComponent(mode.color, if (active) 255 else 140)))
                hits += LightsHit(
                    RectF(cx - d / 2f - gap / 2f, y, cx + d / 2f + gap / 2f, y + rowH),
                    if (stepping) stepAction(room.name) else setAction(room.name, mode), "${room.name} ${mode.label}",
                )
            }
        }
    }

    /** Five brightness steps starting at [left], centred on [cy]; each takes taps between [hitTop] and [hitBottom]. */
    private fun drawBar(canvas: Canvas, room: RoomStatus, left: Float, cy: Float, seg: Float, gap: Float, space: Float, hitTop: Float, hitBottom: Float, hits: MutableList<LightsHit>) {
        val on = room.isOn()
        val level = room.brightness ?: 100
        BAR_LEVELS.forEachIndexed { i, step ->
            val x = left + i * (seg + gap)
            val lit = on && level >= step
            canvas.drawRoundRect(RectF(x, cy - 3f, x + seg, cy + 3f), 3f, 3f, fill(if (lit) room.color else Color.argb(41, 255, 255, 255)).apply {
                if (lit) setShadowLayer(3f, 0f, 0f, ColorUtils.setAlphaComponent(room.color, 170))
            })
            hits += LightsHit(RectF(x - gap / 2f, hitTop, x + seg + gap / 2f, hitBottom), brightAction(room.name, step), "${room.name} brightness $step%")
        }
        val after = left + 5 * seg + 4 * gap + 6f
        if (on && room.brightness != null && left + space - after >= 26f) canvas.drawText("${room.brightness}%", after, cy + 4f, text(11f, 0xFFCFC6EA.toInt(), MEDIUM))
    }

    /** A ring whose coloured part is as long as [level] percent, starting at the top. */
    private fun levelArc(canvas: Canvas, cx: Float, cy: Float, r: Float, width: Float, color: Int, track: Int, level: Int) {
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeCap = Paint.Cap.ROUND
        }
        val box = RectF(cx - r, cy - r, cx + r, cy + r)
        canvas.drawOval(box, stroke.apply { this.color = track })
        canvas.drawArc(box, -90f, 360f * level.coerceIn(1, 100) / 100f, false, stroke.apply { this.color = color })
    }

    private fun sunIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        canvas.drawCircle(cx, cy, r * 0.45f, fill(color))
        val ray = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeWidth = 1.5f
            strokeCap = Paint.Cap.ROUND
        }
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            canvas.drawLine(cx + (r * 0.7f * Math.cos(a)).toFloat(), cy + (r * 0.7f * Math.sin(a)).toFloat(), cx + (r * Math.cos(a)).toFloat(), cy + (r * Math.sin(a)).toFloat(), ray)
        }
    }

    /** A dark pill with a sun and the room's level; returns its right edge. */
    private fun sunPill(canvas: Canvas, room: RoomStatus, left: Float, cy: Float, rightAligned: Boolean): RectF {
        val label = if (room.isOn() && room.brightness != null) "${room.brightness}%" else "–"
        val paint = text(12f, Color.WHITE, MEDIUM)
        val width = 10f + 12f + 5f + paint.measureText(label) + 10f
        val x = if (rightAligned) left - width else left
        val rect = RectF(x, cy - 12f, x + width, cy + 12f)
        canvas.drawRoundRect(rect, 12f, 12f, fill(Color.argb(150, 10, 8, 20)))
        sunIcon(canvas, x + 16f, cy, 6f, Color.WHITE)
        canvas.drawText(label, x + 27f, cy + 4.2f, paint)
        return rect
    }

    // ---- Room page: one room's ten-step dimmer ----

    private fun drawPage(canvas: Canvas, room: RoomStatus, w: Float, h: Float, top: Float, compact: Boolean, hits: MutableList<LightsHit>) {
        val on = room.isOn()
        val level = room.brightness ?: 100
        val big = text(if (compact) 24f else 40f, Color.WHITE, BOLD)
        val value = if (on) "$level%" else "Off"
        val sub = text(13f, if (on) room.color else DIM_TEXT, MEDIUM)
        val stepsTop: Float
        val backH = if (compact) 26f else 32f
        if (compact) {
            canvas.drawText(value, 18f, top + 24f, big)
            canvas.drawText(room.label, 18f + big.measureText(value) + 10f, top + 24f, sub)
            stepsTop = top + 34f
        } else {
            canvas.drawText(value, 18f, top + 40f, big)
            canvas.drawText(room.label, 18f, top + 60f, sub)
            stepsTop = top + 74f
        }
        val stepsBottom = h - backH - if (compact) 16f else 26f
        val gap = 5f
        val stepW = (w - 36f - gap * 9) / 10f
        for (i in 1..10) {
            val x = 18f + (i - 1) * (stepW + gap)
            val height = (stepsBottom - stepsTop) * (0.2f + i * 0.08f)
            val lit = on && level >= i * 10
            canvas.drawRoundRect(RectF(x, stepsBottom - height, x + stepW, stepsBottom), 7f, 7f, fill(if (lit) room.color else Color.argb(36, 255, 255, 255)).apply {
                if (lit) setShadowLayer(5f, 0f, 0f, ColorUtils.setAlphaComponent(room.color, 150))
            })
            hits += LightsHit(RectF(x - gap / 2f, stepsTop - 4f, x + stepW + gap / 2f, stepsBottom + 4f), brightAction(room.name, i * 10), "${room.name} brightness ${i * 10}%")
        }
        val back = text(13f, Color.WHITE, MEDIUM)
        val backW = back.measureText("‹ All rooms") + 28f
        val rect = RectF(16f, h - backH - if (compact) 8f else 14f, 16f + backW, h - if (compact) 8f else 14f)
        canvas.drawRoundRect(rect, backH, backH, fill(Color.argb(31, 255, 255, 255)))
        canvas.drawText("‹ All rooms", rect.left + 14f, rect.centerY() + 4.5f, back)
        hits += LightsHit(RectF(0f, rect.top - 6f, rect.right + 16f, h), ACTION_BACK, "Back to all rooms")
    }

    private fun powerIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -60f, 300f, false, stroke)
        canvas.drawLine(cx, cy - r - 2f, cx, cy - r * 0.25f, stroke)
    }

    // ---- Glow tiles: a lit tile per room ----

    private fun drawTiles(canvas: Canvas, scene: LightsScene, w: Float, h: Float, top: Float, hits: MutableList<LightsHit>) {
        val n = scene.rooms.size
        val cols = if (n == 1) 1 else 2
        val rows = ceil(n / cols.toFloat()).toInt()
        val pad = 12f
        val gap = if (h < 230f) 8f else 10f
        val areaTop = top + if (h < 230f) 0f else 6f
        val tileW = (w - pad * 2 - gap * (cols - 1)) / cols
        val tileH = (h - areaTop - pad - gap * (rows - 1)) / rows
        val tall = tileH >= 100f
        scene.rooms.forEachIndexed { i, room ->
            val left = pad + (i % cols) * (tileW + gap)
            val y = areaTop + (i / cols) * (tileH + gap)
            val rect = RectF(left, y, left + tileW, y + tileH)
            val radius = min(22f, tileH / 3f)
            val on = room.isOn()
            val k = room.glow()
            val save = canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) })
            canvas.drawRect(rect, fill(0xFF17132A.toInt()))
            if (on) {
                // A lamp just above the tile shining down into it.
                val c = room.color
                canvas.save()
                canvas.translate(rect.centerX(), rect.top - tileH * 0.1f)
                canvas.scale(tileW * 1.2f, tileH * 0.95f)
                canvas.drawCircle(0f, 0f, 1f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        0f, 0f, 1f,
                        intArrayOf(ColorUtils.setAlphaComponent(c, (242 * k).roundToInt()), ColorUtils.setAlphaComponent(c, (115 * k).roundToInt()), Color.TRANSPARENT),
                        floatArrayOf(0f, 0.38f, 0.75f), Shader.TileMode.CLAMP,
                    )
                })
                canvas.restore()
            }
            canvas.restoreToCount(save)
            canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1f
                color = Color.argb(20, 255, 255, 255)
            })

            val stacked = !tall && tileW < 150f
            val dot = if (tall) 32f else if (stacked) min(24f, tileH - 30f).coerceAtLeast(14f) else min(26f, tileH - 12f)
            val dotGap = if (tall) 12f else 5f
            val dotsW = 3 * dot + 2 * dotGap
            val textColor = if (on) Color.WHITE else DIM_TEXT
            val dotsLeft: Float
            val dotsCy: Float
            // Short tiles have no room for a bar or a sun button, so the lit colour steps the level there.
            val barred = scene.dimmer == LightsDimmer.BAR && tileH >= 112f && tileW >= 150f
            val paged = scene.dimmer == LightsDimmer.PAGE && tall && tileW >= 150f
            val steps = !barred && !paged
            val extra = mutableListOf<LightsHit>()
            if (tall) {
                val name = fitted(room.name, 19f, 13f, textColor, BOLD, tileW - 28f).shadowed(on)
                canvas.drawText(clip(room.name, name, tileW - 28f), left + 14f, y + 32f, name)
                val status = text(12.5f, textColor, MEDIUM).shadowed(on)
                val pillLeft = if (paged) sunPill(canvas, room, rect.right - 8f, y + 46f, rightAligned = true).also {
                    extra += LightsHit(RectF(it.left - 8f, y + 30f, rect.right, y + 64f), pageAction(room.name), "${room.name} brightness")
                }.left else rect.right
                canvas.drawText(clip(if (steps) room.levelLabel() else room.label, status, pillLeft - 6f - (left + 14f)), left + 14f, y + 49f, status)
                if (barred) drawBar(canvas, room, left + 14f, y + 62f, 18f, 3f, tileW - 22f, y + 53f, y + 73f, extra)
                dotsLeft = rect.centerX() - dotsW / 2f
                dotsCy = rect.bottom - 8f - dot / 2f
            } else if (tileW - 10f - dotsW - 16f < 58f) {
                // Short and narrow tiles: the name above the colours.
                val name = fitted(room.name, 12.5f, 9.5f, textColor, BOLD, tileW - 16f).shadowed(on).apply { textAlign = Paint.Align.CENTER }
                canvas.drawText(clip(room.name, name, tileW - 16f), rect.centerX(), y + 16f, name)
                dotsLeft = rect.centerX() - dotsW / 2f
                dotsCy = (y + 20f + rect.bottom - 3f) / 2f
            } else {
                // Short tiles: the name on the left, the colours beside it.
                val nameRoom = tileW - 10f - dotsW - 8f - 8f
                val twoLines = tileH >= 46f
                val name = fitted(room.name, 15f, 10.5f, textColor, BOLD, nameRoom).shadowed(on)
                canvas.drawText(clip(room.name, name, nameRoom), left + 10f, if (twoLines) rect.centerY() - 1f else rect.centerY() + 5f, name)
                if (twoLines) {
                    val status = text(11f, textColor, MEDIUM).shadowed(on)
                    canvas.drawText(clip(room.levelLabel(), status, nameRoom), left + 10f, rect.centerY() + 13f, status)
                }
                dotsLeft = rect.right - 8f - dotsW
                dotsCy = rect.centerY()
            }
            hits += LightsHit(RectF(rect), toggleAction(room.name), "${room.name}, ${room.label}. Switch ${if (on) "off" else "on"}")
            hits += extra
            LightMode.LOOKS.forEachIndexed { b, mode ->
                val cx = dotsLeft + b * (dot + dotGap) + dot / 2f
                val stepping = steps && room.mode == mode
                if (room.mode == mode && !stepping) canvas.drawCircle(cx, dotsCy, dot / 2f + 2f, fill(Color.WHITE))
                canvas.drawCircle(cx, dotsCy, dot / 2f, fill(0xFF14111F.toInt()))
                if (stepping) levelArc(canvas, cx, dotsCy, dot / 2f + 0.5f, 2.5f, Color.WHITE, Color.argb(56, 255, 255, 255), room.brightness ?: 100)
                canvas.drawCircle(cx, dotsCy, dot / 4f, fill(mode.color))
                val reach = dotGap / 2f
                hits += LightsHit(
                    RectF(cx - dot / 2f - reach, if (tall || stacked) dotsCy - dot / 2f - 5f else rect.top, cx + dot / 2f + reach, rect.bottom),
                    if (stepping) stepAction(room.name) else setAction(room.name, mode), "${room.name} ${mode.label}",
                )
            }
        }
    }

    // ---- Night house: a lit window per room, buttons for the picked room ----

    private fun drawHouse(canvas: Canvas, scene: LightsScene, w: Float, h: Float, top: Float, compact: Boolean, hits: MutableList<LightsHit>) {
        // The level bar gets its own line under the buttons when the widget is tall enough.
        val barLine = if (scene.dimmer == LightsDimmer.BAR && !compact) 26f else 0f
        val strip = (if (compact) 44f else 64f) + barLine
        val sky = RectF(12f, top, w - 12f, h - strip)
        val skyH = sky.height()
        val s = (skyH / 214f).coerceIn(0.4f, 1.25f)
        val save = canvas.save()
        val skyRadius = min(20f, skyH / 4f)
        canvas.clipPath(Path().apply { addRoundRect(sky, skyRadius, skyRadius, Path.Direction.CW) })
        canvas.drawRect(sky, Paint().apply {
            shader = LinearGradient(
                0f, sky.top, 0f, sky.bottom,
                intArrayOf(0xFF141033.toInt(), 0xFF2A1B55.toInt(), 0xFF3A2360.toInt()), floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP,
            )
        })
        val star = fill(Color.WHITE)
        for ((fx, fy, r) in STARS) canvas.drawCircle(sky.left + sky.width() * fx, sky.top + skyH * fy, r, star)
        val moonR = 11f * s.coerceAtLeast(0.6f)
        canvas.drawCircle(sky.right - 26f - moonR, sky.top + 16f * s + moonR, moonR, fill(0xFFF4EEDA.toInt()).apply { setShadowLayer(9f, 0f, 0f, 0x88F4EEDA.toInt()) })

        val wall = 0xFF0C0918.toInt()
        val bodyW = min(sky.width() * 0.76f, sky.width() - 40f)
        val roofW = bodyW + sky.width() * 0.085f
        val roofTop = sky.top + skyH * 0.093f
        val roofH = skyH * 0.215f
        val cx = sky.centerX()
        canvas.drawPath(Path().apply {
            moveTo(cx, roofTop)
            lineTo(cx + roofW / 2f, roofTop + roofH)
            lineTo(cx - roofW / 2f, roofTop + roofH)
            close()
        }, fill(wall))
        val body = RectF(cx - bodyW / 2f, roofTop + roofH - 1f, cx + bodyW / 2f, sky.bottom)
        canvas.drawRect(body, fill(wall))

        val n = scene.rooms.size
        val cols = if (n == 1) 1 else if (n > 4) 3 else 2
        val rows = ceil(n / cols.toFloat()).toInt()
        val pad = 10f * s
        val gap = 9f * s
        val winW = (body.width() - pad * 2 - gap * (cols - 1)) / cols
        val winH = (body.height() - pad * 2 - gap * (rows - 1)) / rows
        val selected = scene.rooms.firstOrNull { it.name == scene.selected } ?: scene.rooms.first()
        val windows = scene.rooms.mapIndexed { i, room ->
            val left = body.left + pad + (i % cols) * (winW + gap)
            val y = body.top + pad + (i / cols) * (winH + gap)
            room to RectF(left, y, left + winW, y + winH)
        }
        // Glows first so a neighbour's wall never covers them.
        for ((room, rect) in windows) {
            if (room.isOn()) canvas.drawRoundRect(rect, 8f, 8f, fill(room.color).apply { setShadowLayer(16f * s, 0f, 0f, ColorUtils.setAlphaComponent(room.color, (170 * room.glow()).roundToInt())) })
        }
        for ((room, rect) in windows) {
            val on = room.isOn()
            if (on) {
                // A dim room's window is the same colour, just less of it.
                val pane = ColorUtils.blendARGB(0xFF1B1730.toInt(), room.color, 0.4f + 0.6f * (room.brightness ?: 100) / 100f)
                canvas.drawRoundRect(rect, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(0f, rect.top, 0f, rect.bottom, pane, ColorUtils.blendARGB(pane, wall, 0.28f), Shader.TileMode.CLAMP)
                })
            } else {
                canvas.drawRoundRect(rect, 8f, 8f, fill(0xFF1B1730.toInt()))
                canvas.drawRoundRect(rect, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 1f
                    color = Color.argb(15, 255, 255, 255)
                })
            }
            val labelColor = if (on) 0xFF1A1024.toInt() else DIM_TEXT
            if (winH >= 40f) {
                val bar = fill(wall)
                val sill = rect.top + winH * 0.6f
                val barW = (3f * s).coerceAtLeast(1.5f)
                canvas.drawRect(rect.centerX() - barW / 2f, rect.top, rect.centerX() + barW / 2f, sill, bar)
                canvas.drawRect(rect.left, sill, rect.right, sill + barW, bar)
                val label = fitted(room.name, (12.5f * s).coerceIn(10f, 14f), 8f, labelColor, BOLD, winW - 6f).apply { textAlign = Paint.Align.CENTER }
                val labelSpace = rect.bottom - sill - barW
                canvas.drawText(clip(room.name, label, winW - 6f), rect.centerX(), rect.bottom - (labelSpace - label.textSize * 0.72f) / 2f, label)
            } else {
                // A window too small for panes is just a lit pane with the room's name.
                val label = fitted(room.name, min(12f, winH * 0.55f), 8f, labelColor, BOLD, winW - 6f).apply { textAlign = Paint.Align.CENTER }
                canvas.drawText(clip(room.name, label, winW - 6f), rect.centerX(), rect.centerY() + label.textSize * 0.36f, label)
            }
            if (room === selected) {
                val o = 3f
                canvas.drawRoundRect(RectF(rect.left - o, rect.top - o, rect.right + o, rect.bottom + o), 8f + o, 8f + o, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2.5f
                    color = Color.WHITE
                })
            }
            hits += LightsHit(
                RectF(rect.left - gap / 2f, rect.top - gap / 2f, rect.right + gap / 2f, rect.bottom + gap / 2f),
                selectAction(room.name), "${room.name}, ${room.label}. Pick this room",
            )
        }
        canvas.restoreToCount(save)

        // The picked room and its four buttons.
        val chipH = if (compact) 30f else 38f
        val cy = h - barLine - (strip - barLine) / 2f - if (compact) 0f else 1f
        val chipText = text(12.5f, INK, BOLD)
        val chipPad = if (w < 350f) 8f else 10f
        val chipGap = 6f
        val widths = LightMode.entries.map { chipText.measureText(it.label) + chipPad * 2 }
        var x = w - 12f - widths.sum() - chipGap * 3
        val nameRoom = x - 8f - 14f
        val on = selected.isOn()
        val name = fitted(selected.name, 14f, 10.5f, Color.WHITE, BOLD, nameRoom)
        var steps = scene.dimmer == LightsDimmer.TAP
        val stripTop = h - strip
        if (scene.dimmer == LightsDimmer.BAR && compact && nameRoom >= 86f) {
            // Short widgets: the bar takes the name's place; the white outline says which room.
            val seg = ((nameRoom - 4 * 3f) / 5f).coerceAtMost(22f)
            drawBar(canvas, selected, 14f, cy, seg, 3f, 5 * seg + 4 * 3f, stripTop, h, hits)
        } else if (name.measureText(selected.name) > nameRoom) {
            // Too narrow for the name: the white outline already says which room, so centre the buttons.
            x = (w - widths.sum() - chipGap * 3) / 2f
            if (compact || scene.dimmer == LightsDimmer.PAGE) steps = true
        } else if (compact) {
            val paging = scene.dimmer == LightsDimmer.PAGE
            canvas.drawText(clip(selected.name + if (paging) " ›" else "", name, nameRoom), 14f, cy + 5f, name)
            if (paging) hits += LightsHit(RectF(0f, stripTop, x - 4f, h), pageAction(selected.name), "${selected.name} brightness")
            if (scene.dimmer == LightsDimmer.BAR) steps = true
        } else if (scene.dimmer == LightsDimmer.PAGE) {
            canvas.drawText(clip(selected.name, name, nameRoom), 14f, cy - 8f, name)
            sunPill(canvas, selected, 12f, cy + 12f, rightAligned = false)
            hits += LightsHit(RectF(0f, stripTop, x - 4f, h), pageAction(selected.name), "${selected.name} brightness")
        } else {
            canvas.drawText(clip(selected.name, name, nameRoom), 14f, cy - 1f, name)
            val now = text(11.5f, 0xFFBDB5DC.toInt(), MEDIUM)
            val line = when {
                steps && on && selected.brightness != null -> selected.levelLabel()
                on || selected.mode == LightMode.OFF -> "${selected.label} now"
                else -> selected.label
            }
            canvas.drawText(clip(line, now, nameRoom), 14f, cy + 14f, now)
        }
        if (barLine > 0f) {
            val label = text(12f, 0xFFCFC6EA.toInt(), MEDIUM)
            canvas.drawText("Brightness", 14f, h - 13f, label)
            val barLeft = 14f + label.measureText("Brightness") + 12f
            val seg = ((w - 14f - 40f - barLeft - 4 * 3f) / 5f).coerceIn(14f, 34f)
            drawBar(canvas, selected, barLeft, h - 17f, seg, 3f, w - 14f - barLeft, h - barLine - 4f, h, hits)
        }
        LightMode.entries.forEachIndexed { i, mode ->
            val rect = RectF(x, cy - chipH / 2f, x + widths[i], cy + chipH / 2f)
            val active = selected.mode == mode
            if (active) {
                val o = 2f
                canvas.drawRoundRect(RectF(rect.left - o, rect.top - o, rect.right + o, rect.bottom + o), chipH, chipH, fill(Color.WHITE).apply {
                    if (mode != LightMode.OFF) setShadowLayer(8f, 0f, 0f, ColorUtils.setAlphaComponent(mode.color, 230))
                })
            }
            if (mode == LightMode.OFF) {
                canvas.drawRoundRect(rect, chipH, chipH, fill(0xFF2B2540.toInt()))
                canvas.drawRoundRect(rect, chipH, chipH, fill(Color.argb(36, 255, 255, 255)))
            } else {
                canvas.drawRoundRect(rect, chipH, chipH, fill(mode.color))
            }
            val stepping = steps && active && mode != LightMode.OFF
            if (stepping) {
                // A dark line along the button's foot, as long as the brightness.
                val clipSave = canvas.save()
                canvas.clipPath(Path().apply { addRoundRect(rect, chipH, chipH, Path.Direction.CW) })
                canvas.drawRect(rect.left, rect.bottom - 5f, rect.left + rect.width() * (selected.brightness ?: 100) / 100f, rect.bottom, fill(INK))
                canvas.restoreToCount(clipSave)
            }
            chipText.color = if (mode == LightMode.OFF) Color.WHITE else INK
            canvas.drawText(mode.label, rect.left + chipPad, cy + 4.5f - if (stepping) 1.5f else 0f, chipText)
            hits += LightsHit(
                RectF(rect.left - chipGap / 2f, h - strip, rect.right + chipGap / 2f, h - barLine),
                if (stepping) stepAction(selected.name) else setAction(selected.name, mode), "${selected.name} ${mode.label}",
            )
            x += widths[i] + chipGap
        }
    }

    private val STARS = listOf(
        Triple(0.12f, 0.18f, 0.9f), Triple(0.30f, 0.09f, 0.9f), Triple(0.84f, 0.14f, 0.9f),
        Triple(0.66f, 0.07f, 0.6f), Triple(0.93f, 0.30f, 0.6f), Triple(0.05f, 0.36f, 0.6f),
    )

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    private fun text(size: Float, color: Int, typeface: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        this.typeface = typeface
    }

    /** Text at [size], shrunk as far as [minSize] to fit [room]. */
    private fun fitted(value: String, size: Float, minSize: Float, color: Int, typeface: Typeface, room: Float): TextPaint {
        val paint = text(size, color, typeface)
        while (paint.textSize > minSize && paint.measureText(value) > room) paint.textSize -= 0.5f
        return paint
    }

    private fun clip(value: String, paint: TextPaint, room: Float): String {
        if (paint.textAlign == Paint.Align.CENTER) {
            return if (paint.measureText(value) <= room) value else TextUtils.ellipsize(value, paint, room, TextUtils.TruncateAt.END).toString()
        }
        return TextUtils.ellipsize(value, paint, room.coerceAtLeast(1f), TextUtils.TruncateAt.END).toString()
    }

    private fun TextPaint.shadowed(on: Boolean) = apply { if (on) setShadowLayer(3f, 0f, 1f, Color.argb(120, 0, 0, 0)) }

    private fun wrap(value: String, paint: Paint, room: Float): List<String> {
        val lines = mutableListOf<String>()
        var line = ""
        for (word in value.split(' ')) {
            val next = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(next) > room && line.isNotEmpty()) {
                lines += line
                line = word
            } else {
                line = next
            }
        }
        if (line.isNotEmpty()) lines += line
        return lines
    }
}
