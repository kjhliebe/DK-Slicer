package com.dk.slicer.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.dk.slicer.core.LayerPreview
import com.dk.slicer.core.PathType
import kotlin.math.max
import kotlin.math.min

val PathColors: Map<Int, Color> = mapOf(
    PathType.SKIRT.ordinal to Color(0xFF8BC34A),
    PathType.OUTER_WALL.ordinal to Color(0xFFFF7A1A),
    PathType.INNER_WALL.ordinal to Color(0xFFFFC53D),
    PathType.SOLID.ordinal to Color(0xFFD45DDB),
    PathType.INFILL.ordinal to Color(0xFF38BDF8),
    LayerPreview.TRAVEL.toInt() to Color(0x88A0AEC0),
)

val PathLabels = listOf(
    PathType.SKIRT.ordinal to "스커트",
    PathType.OUTER_WALL.ordinal to "외벽",
    PathType.INNER_WALL.ordinal to "내벽",
    PathType.SOLID.ordinal to "솔리드",
    PathType.INFILL.ordinal to "채우기",
    LayerPreview.TRAVEL.toInt() to "이동",
)

/** Splits a layer's segments into per-type line arrays for Canvas.drawLines. */
private fun groupByType(l: LayerPreview): Map<Int, FloatArray> {
    val counts = IntArray(6)
    for (t in l.types) counts[t.toInt()]++
    val arrs = Array(6) { FloatArray(counts[it] * 4) }
    val pos = IntArray(6)
    for (i in l.types.indices) {
        val t = l.types[i].toInt()
        System.arraycopy(l.segs, i * 4, arrs[t], pos[t], 4); pos[t] += 4
    }
    return (0 until 6).filter { counts[it] > 0 }.associateWith { arrs[it] }
}

/** Top-down toolpath view of one layer; pinch to zoom, drag to pan. */
@Composable
fun LayerPreviewView(
    layers: List<LayerPreview>,
    layerIndex: Int,
    showTravel: Boolean,
    lineWidthMm: Float,
    bedX: Float,
    bedY: Float,
    modifier: Modifier = Modifier,
) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val cur = layers.getOrNull(layerIndex)
    val below = layers.getOrNull(layerIndex - 1)
    val grouped = remember(cur) { cur?.let { groupByType(it) } ?: emptyMap() }
    val groupedBelow = remember(below) { below?.let { groupByType(it) } ?: emptyMap() }
    // fit the extrusion bounds of the whole print initially
    val fit = remember(layers) {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (l in layers) for (i in l.types.indices) {
            if (l.types[i] == LayerPreview.TRAVEL) continue
            for (k in 0 until 2) {
                val x = l.segs[i * 4 + k * 2]; val y = l.segs[i * 4 + k * 2 + 1]
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
            }
        }
        if (x0 == Float.MAX_VALUE) floatArrayOf(0f, 0f, bedX, bedY) else floatArrayOf(x0 - 5, y0 - 5, x1 + 5, y1 + 5)
    }
    val paint = remember { Paint().apply { isAntiAlias = true; strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE } }

    Canvas(
        modifier.pointerInput(Unit) {
            detectTransformGestures { _, p, z, _ ->
                zoom = (zoom * z).coerceIn(0.3f, 30f)
                pan += p
            }
        }
    ) {
        val w = fit[2] - fit[0]; val h = fit[3] - fit[1]
        val base = min(size.width / w, size.height / h)
        val s = base * zoom
        val cx = (fit[0] + fit[2]) / 2; val cy = (fit[1] + fit[3]) / 2
        val tx = size.width / 2 + pan.x - cx * s
        val ty = size.height / 2 + pan.y + cy * s
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            nc.save()
            nc.translate(tx, ty)
            nc.scale(s, -s) // Y up like the printer
            // bed
            paint.style = Paint.Style.FILL; paint.color = 0xFF1E252E.toInt()
            nc.drawRect(0f, 0f, bedX, bedY, paint)
            paint.style = Paint.Style.STROKE; paint.color = 0xFF2E3742.toInt(); paint.strokeWidth = 1f / s
            var g = 0f
            while (g <= bedX + 0.1f) { nc.drawLine(g, 0f, g, bedY, paint); g += 10f }
            g = 0f
            while (g <= bedY + 0.1f) { nc.drawLine(0f, g, bedX, g, paint); g += 10f }
            // layer below (context)
            paint.color = 0x40FFFFFF; paint.strokeWidth = max(lineWidthMm, 1.2f / s)
            for ((t, arr) in groupedBelow) if (t != LayerPreview.TRAVEL.toInt()) nc.drawLines(arr, paint)
            // current layer
            for ((t, arr) in grouped) {
                if (t == LayerPreview.TRAVEL.toInt()) continue
                paint.color = PathColors[t]!!.toArgbInt()
                paint.strokeWidth = max(lineWidthMm * 0.9f, 1.5f / s)
                nc.drawLines(arr, paint)
            }
            if (showTravel) grouped[LayerPreview.TRAVEL.toInt()]?.let {
                paint.color = PathColors[LayerPreview.TRAVEL.toInt()]!!.toArgbInt(); paint.strokeWidth = 1f / s
                nc.drawLines(it, paint)
            }
            nc.restore()
        }
    }
}

fun Color.toArgbInt(): Int =
    ((alpha * 255).toInt() shl 24) or ((red * 255).toInt() shl 16) or ((green * 255).toInt() shl 8) or (blue * 255).toInt()
