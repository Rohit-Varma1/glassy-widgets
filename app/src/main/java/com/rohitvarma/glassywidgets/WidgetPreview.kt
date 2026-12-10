package com.rohitvarma.glassywidgets

import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** Inflates the real widget views over a backdrop in the wallpaper's colours. */
@Composable
internal fun WidgetPreview(kind: WidgetKind, widgetId: Int, style: WidgetStyle, widthDp: Float, heightDp: Float, permitted: Boolean) {
    val context = LocalContext.current
    val wallpaper = remember { Color(wallpaperAccent(context)) }
    val maxWidth = LocalConfiguration.current.screenWidthDp - 32f
    // Keep a tall widget from pushing the settings off screen.
    val scale = minOf(maxWidth / widthDp, 300f / heightDp, 1f)
    Box(
        Modifier
            .padding(16.dp)
            .fillMaxWidth()
            .height((heightDp * scale + 40).dp)
            .background(
                Brush.verticalGradient(listOf(Color(0xFF050507), wallpaper.copy(alpha = 0.55f), Color(0xFF050507))),
                RoundedCornerShape(24.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Rebuilt when access is granted so the preview fills with events straight away.
        key(permitted) {
            AndroidView(
                factory = { FrameLayout(it) },
                update = { frame ->
                    frame.removeAllViews()
                    val views = when (kind) {
                        WidgetKind.MONTH -> MonthWidget.buildViews(context, widgetId, style, widthDp, heightDp)
                        WidgetKind.AGENDA -> AgendaWidget.buildViews(context, widgetId, style, widthDp, heightDp, preview = true)
                        WidgetKind.TASKS -> TasksWidget.buildViews(context, widgetId, style, widthDp, heightDp, preview = true)
                        WidgetKind.LIGHTS -> LightsWidget.buildViews(context, widgetId, style, widthDp, heightDp)
                    }
                    runCatching { frame.addView(views.apply(context, frame)) }
                },
                // Laid out at the widget's real size, then shrunk to fit.
                modifier = Modifier
                    .requiredSize(widthDp.dp, heightDp.dp)
                    .graphicsLayer(scaleX = scale, scaleY = scale),
            )
        }
    }
}
