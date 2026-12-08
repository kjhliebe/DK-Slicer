package com.dk.slicer.ui

import android.graphics.Paint
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.dk.slicer.core.PlacedObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Triangles prepared for display: world coords + per-triangle unit normal + object index. */
class DisplayMesh(val tris: FloatArray, val normals: FloatArray, val owner: IntArray, val ids: LongArray, val maxZ: Float) {
    val count get() = owner.size
}

private const val MAX_DISPLAY_TRIS = 80_000

fun buildDisplayMesh(objects: List<PlacedObject>): DisplayMesh {
    val meshes = objects.map { it.placedMesh() }
    val total = meshes.sumOf { it.triangleCount }
    val stride = max(1, (total + MAX_DISPLAY_TRIS - 1) / MAX_DISPLAY_TRIS)
    val n = meshes.sumOf { (it.triangleCount + stride - 1) / stride }
    val tris = FloatArray(n * 9); val normals = FloatArray(n * 3); val owner = IntArray(n)
    var o = 0; var maxZ = 1f
    for ((mi, m) in meshes.withIndex()) {
        val t = m.tris
        var i = 0
        while (i < m.triangleCount) {
            val b = i * 9
            System.arraycopy(t, b, tris, o * 9, 9)
            val ux = t[b + 3] - t[b]; val uy = t[b + 4] - t[b + 1]; val uz = t[b + 5] - t[b + 2]
            val vx = t[b + 6] - t[b]; val vy = t[b + 7] - t[b + 1]; val vz = t[b + 8] - t[b + 2]
            var nx = uy * vz - uz * vy; var ny = uz * vx - ux * vz; var nz = ux * vy - uy * vx
            val l = sqrt(nx * nx + ny * ny + nz * nz).takeIf { it > 0f } ?: 1f
            nx /= l; ny /= l; nz /= l
            normals[o * 3] = nx; normals[o * 3 + 1] = ny; normals[o * 3 + 2] = nz
            owner[o] = mi
            maxZ = max(maxZ, max(t[b + 2], max(t[b + 5], t[b + 8])))
            o++
            i += stride
        }
    }
    return DisplayMesh(tris, normals, owner, objects.map { it.id }.toLongArray(), maxZ)
}

/** Orthographic isometric view of the plate with drag-to-orbit and pinch zoom. */
@Composable
fun Model3DView(
    objects: List<PlacedObject>,
    selectedId: Long?,
    bedX: Float,
    bedY: Float,
    modifier: Modifier = Modifier,
) {
    val mesh by produceState<DisplayMesh?>(null, objects) {
        value = withContext(Dispatchers.Default) { buildDisplayMesh(objects) }
    }
    var yaw by remember { mutableFloatStateOf(-30f) }
    var pitch by remember { mutableFloatStateOf(35f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val paint = remember { Paint().apply { isAntiAlias = true } }
    val linePaint = remember { Paint().apply { isAntiAlias = true; strokeWidth = 1.5f } }

    Canvas(
        modifier.pointerInput(Unit) {
            detectTransformGestures { _, pan, z, _ ->
                yaw += pan.x * 0.35f
                pitch = (pitch + pan.y * 0.35f).coerceIn(5f, 90f)
                zoom = (zoom * z).coerceIn(0.4f, 8f)
            }
        }
    ) {
        val m = mesh
        val cy0 = (m?.maxZ ?: 20f).coerceAtMost(240f) / 2f
        val yr = Math.toRadians(yaw.toDouble()); val pr = Math.toRadians(pitch.toDouble())
        val cyw = cos(yr).toFloat(); val syw = sin(yr).toFloat()
        val cp = cos(pr).toFloat(); val sp = sin(pr).toFloat()
        val diag = sqrt(bedX * bedX + bedY * bedY)
        val scale = min(size.width, size.height) / (diag * 1.05f) * zoom
        val ox = size.width / 2; val oy = size.height / 2
        val bcx = bedX / 2; val bcy = bedY / 2
        // projection helpers
        fun sx(x: Float, y: Float): Float { val xc = x - bcx; val yc = y - bcy; return ox + scale * (xc * cyw - yc * syw) }
        fun sy(x: Float, y: Float, z: Float): Float {
            val xc = x - bcx; val yc = y - bcy
            val y1 = xc * syw + yc * cyw
            return oy - scale * ((z - cy0 * 0.5f) * cp + y1 * sp)
        }
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            // bed plate
            val bed = android.graphics.Path().apply {
                moveTo(sx(0f, 0f), sy(0f, 0f, 0f)); lineTo(sx(bedX, 0f), sy(bedX, 0f, 0f))
                lineTo(sx(bedX, bedY), sy(bedX, bedY, 0f)); lineTo(sx(0f, bedY), sy(0f, bedY, 0f)); close()
            }
            paint.style = Paint.Style.FILL; paint.color = 0xFF1E252E.toInt()
            nc.drawPath(bed, paint)
            linePaint.color = 0xFF2E3742.toInt(); linePaint.strokeWidth = 1f
            var g = 0f
            while (g <= bedX + 0.1f) { nc.drawLine(sx(g, 0f), sy(g, 0f, 0f), sx(g, bedY), sy(g, bedY, 0f), linePaint); g += 20f }
            g = 0f
            while (g <= bedY + 0.1f) { nc.drawLine(sx(0f, g), sy(0f, g, 0f), sx(bedX, g), sy(bedX, g, 0f), linePaint); g += 20f }
            // origin axes
            linePaint.strokeWidth = 3f
            linePaint.color = 0xFFE5484D.toInt(); nc.drawLine(sx(0f, 0f), sy(0f, 0f, 0f), sx(30f, 0f), sy(30f, 0f, 0f), linePaint)
            linePaint.color = 0xFF46A758.toInt(); nc.drawLine(sx(0f, 0f), sy(0f, 0f, 0f), sx(0f, 30f), sy(0f, 30f, 0f), linePaint)

            if (m == null || m.count == 0) return@drawIntoCanvas
            val t = m.tris; val nrm = m.normals
            // visible triangles, depth-sorted (painter's algorithm)
            val keys = LongArray(m.count)
            var vis = 0
            for (i in 0 until m.count) {
                val nx = nrm[i * 3]; val ny = nrm[i * 3 + 1]; val nz = nrm[i * 3 + 2]
                val ny1 = nx * syw + ny * cyw
                val facing = -ny1 * cp + nz * sp
                if (facing <= 0f) continue
                val b = i * 9
                val xc = (t[b] + t[b + 3] + t[b + 6]) / 3 - bcx; val yc = (t[b + 1] + t[b + 4] + t[b + 7]) / 3 - bcy
                val zc = (t[b + 2] + t[b + 5] + t[b + 8]) / 3
                val y1 = xc * syw + yc * cyw
                val depth = -y1 * cp + zc * sp // larger = closer
                val q = ((depth + 1000f) * 30f).toLong().coerceIn(0, 0xFFFFFF)
                keys[vis++] = (q shl 32) or i.toLong()
            }
            java.util.Arrays.sort(keys, 0, vis)
            val verts = FloatArray(vis * 6)
            val colors = IntArray(vis * 3)
            // light from upper-left-front in view space
            for (k in 0 until vis) {
                val i = (keys[k] and 0xffffffffL).toInt()
                val b = i * 9
                for (v in 0 until 3) {
                    verts[k * 6 + v * 2] = sx(t[b + v * 3], t[b + v * 3 + 1])
                    verts[k * 6 + v * 2 + 1] = sy(t[b + v * 3], t[b + v * 3 + 1], t[b + v * 3 + 2])
                }
                val nx = nrm[i * 3]; val ny = nrm[i * 3 + 1]; val nz = nrm[i * 3 + 2]
                val vx = nx * cyw - ny * syw
                val ny1 = nx * syw + ny * cyw
                val vz = -ny1 * cp + nz * sp
                val vy = nz * cp + ny1 * sp
                val lambert = (0.35f + 0.65f * max(0f, (-0.35f * vx + 0.55f * vy + 0.75f * vz))).coerceIn(0f, 1f)
                val sel = m.ids[m.owner[i]] == selectedId
                val (r, gg, bb) = if (sel) Triple(255f, 140f, 50f) else Triple(170f, 190f, 215f)
                val col = (0xFF shl 24) or ((r * lambert).toInt() shl 16) or ((gg * lambert).toInt() shl 8) or (bb * lambert).toInt()
                colors[k * 3] = col; colors[k * 3 + 1] = col; colors[k * 3 + 2] = col
            }
            if (Build.VERSION.SDK_INT >= 29 || !nc.isHardwareAccelerated) {
                paint.style = Paint.Style.FILL; paint.color = 0xFFFFFFFF.toInt()
                nc.drawVertices(android.graphics.Canvas.VertexMode.TRIANGLES, verts.size, verts, 0, null, 0, colors, 0, null, 0, 0, paint)
            } else {
                val path = android.graphics.Path()
                paint.style = Paint.Style.FILL
                for (k in 0 until vis) {
                    path.reset()
                    path.moveTo(verts[k * 6], verts[k * 6 + 1]); path.lineTo(verts[k * 6 + 2], verts[k * 6 + 3]); path.lineTo(verts[k * 6 + 4], verts[k * 6 + 5]); path.close()
                    paint.color = colors[k * 3]
                    nc.drawPath(path, paint)
                }
            }
        }
    }
}
