package com.dk.slicer.core

import java.io.Writer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Toolpath preview of one layer: [segs] = x1,y1,x2,y2 (mm); [types] = PathType.ordinal or TRAVEL. */
class LayerPreview(val z: Double, val segs: FloatArray, val types: ByteArray) {
    companion object { const val TRAVEL: Byte = 5 }
}

class GCodeStats(
    val layerCount: Int,
    val timeSec: Double,
    val filamentMm: Double,
    val filamentGrams: Double,
    val minX: Double, val minY: Double, val maxX: Double, val maxY: Double, val maxZ: Double,
    val retractions: Int,
) {
    fun insideBed(s: SliceSettings) = layerCount > 0 && minX >= 0 && minY >= 0 && maxX <= s.bedX && maxY <= s.bedY && maxZ <= s.maxZ
}

/** Marlin G-code writer: absolute XYZ, relative E (M83). */
class GCodeWriter(private val s: SliceSettings, private val version: String = "1.0") {
    private val accel = 500.0 // mm/s², Anet A8 class
    private val filArea = PI * (s.filamentDiameter / 2) * (s.filamentDiameter / 2)

    fun ePerMm(h: Double): Double {
        val w = s.extrusionWidth
        val area = if (w > h) (w - h) * h + PI * (h / 2) * (h / 2) else w * h
        return area / filArea * s.extrusionMultiplier
    }

    /** Two passes: statistics first (for header & M73), then real output. */
    fun write(layers: List<SlicedLayer>, out: Writer, title: String = "model", progress: (Float) -> Unit = {}): Pair<GCodeStats, List<LayerPreview>> {
        val dry = Pass(layers, null, null, title, false)
        dry.run {}
        val real = Pass(layers, out, dry, title, true)
        real.run(progress)
        out.flush()
        return real.stats() to real.previews
    }

    private inner class Pass(
        val layers: List<SlicedLayer>,
        val out: Writer?,
        val prev: Pass?,
        val title: String,
        val collectPreview: Boolean,
    ) {
        var x = 0.0; var y = 0.0; var z = 0.0
        var f = 0.0
        var retracted = false
        var eTotal = 0.0
        var time = 0.0
        var retractions = 0
        var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE; var maxZ = 0.0
        val layerEndTime = DoubleArray(layers.size)
        val previews = ArrayList<LayerPreview>()
        private var segBuf = FloatArray(4096); private var segN = 0
        private var typeBuf = ByteArray(1024)

        fun line(sx: String) { out?.write(sx); out?.write("\n") }
        fun n(v: Double, d: Int = 3): String {
            val r = String.format(Locale.US, "%.${d}f", v)
            var e = r.length
            if (r.contains('.')) { while (e > 0 && r[e - 1] == '0') e--; if (e > 0 && r[e - 1] == '.') e-- }
            val t = r.substring(0, e)
            return if (t == "-0") "0" else t
        }

        fun stats() = GCodeStats(
            layers.size, time, eTotal, eTotal * filArea / 1000.0 * s.filamentDensity,
            if (minX == Double.MAX_VALUE) 0.0 else minX, if (minY == Double.MAX_VALUE) 0.0 else minY,
            if (maxX == -Double.MAX_VALUE) 0.0 else maxX, if (maxY == -Double.MAX_VALUE) 0.0 else maxY, maxZ, retractions,
        )

        private fun addSeg(x1: Double, y1: Double, x2: Double, y2: Double, type: Byte) {
            if (!collectPreview) return
            if ((segN + 1) * 4 > segBuf.size) segBuf = segBuf.copyOf(segBuf.size * 2)
            if (segN + 1 > typeBuf.size) typeBuf = typeBuf.copyOf(typeBuf.size * 2)
            segBuf[segN * 4] = x1.toFloat(); segBuf[segN * 4 + 1] = y1.toFloat()
            segBuf[segN * 4 + 2] = x2.toFloat(); segBuf[segN * 4 + 3] = y2.toFloat()
            typeBuf[segN] = type; segN++
        }

        private fun retract() {
            if (retracted || s.retractLength <= 0) return
            line("G1 E-${n(s.retractLength, 4)} F${(s.retractSpeed * 60).roundToInt()}")
            time += s.retractLength / s.retractSpeed
            retracted = true; retractions++
            if (s.zHop > 0) { line("G1 Z${n(z + s.zHop)} F600"); time += s.zHop / 10.0 }
        }

        private fun unretract() {
            if (!retracted) return
            if (s.zHop > 0) { line("G1 Z${n(z)} F600"); time += s.zHop / 10.0 }
            line("G1 E${n(s.retractLength, 4)} F${(s.retractSpeed * 60).roundToInt()}")
            time += s.retractLength / s.retractSpeed
            retracted = false
        }

        private fun travel(tx: Double, ty: Double, outline: List<LongArray>, boxes: List<LongArray>) {
            val d = hypot(tx - x, ty - y)
            if (d < 0.001) return
            if (d > s.retractMinTravel && crosses(x, y, tx, ty, outline, boxes)) retract()
            val v = s.travelSpeed
            line("G0 X${n(tx)} Y${n(ty)} F${(v * 60).roundToInt()}")
            f = v * 60
            time += trapezoid(d, v)
            addSeg(x, y, tx, ty, LayerPreview.TRAVEL)
            x = tx; y = ty
        }

        private fun trapezoid(d: Double, v: Double): Double {
            val dAcc = v * v / accel
            return if (d < dAcc) 2 * sqrt(d / accel) else d / v + v / accel
        }

        fun run(progress: (Float) -> Unit) {
            val total = prev?.time ?: 1.0
            header()
            start()
            for ((li, layer) in layers.withIndex()) {
                line(";LAYER:$li")
                line(";Z:${n(layer.z)}")
                if (prev != null) {
                    val done = if (li == 0) 0.0 else prev.layerEndTime[li - 1]
                    val pct = (done / total * 100).toInt().coerceIn(0, 99)
                    val remMin = ((total - done) / 60).roundToInt().coerceAtLeast(0)
                    line("M73 P$pct R$remMin")
                }
                if (li + 1 == s.fanFromLayer && s.fanPercent > 0) line("M106 S${(s.fanPercent * 255 / 100.0).roundToInt()}")
                if (li > 0) retract() // retract on layer change
                z = layer.z
                maxZ = max(maxZ, z)
                line("G1 Z${n(z)} F600")
                time += layer.height / 10.0
                val boxes = layer.outline.map { bbox(it) }
                val eMm = ePerMm(layer.height)
                var lastType: PathType? = null
                for (p in layer.paths) {
                    val speed = when {
                        li == 0 -> s.firstLayerSpeed
                        p.type == PathType.OUTER_WALL || p.type == PathType.INNER_WALL || p.type == PathType.SKIRT -> s.perimeterSpeed
                        else -> s.printSpeed
                    }
                    if (p.type != lastType) { line(";TYPE:${p.type.name}"); lastType = p.type }
                    val px = p.pts
                    travel(px[0] / 1000.0, px[1] / 1000.0, layer.outline, boxes)
                    unretract()
                    val cnt = p.pointCount
                    val last = if (p.closed) cnt else cnt - 1
                    var first = true
                    var extruded = 0.0
                    for (k in 1..last) {
                        val idx = if (k == cnt) 0 else k
                        val nx = px[idx * 2] / 1000.0; val ny = px[idx * 2 + 1] / 1000.0
                        val d = hypot(nx - x, ny - y)
                        if (d < 0.0005) continue
                        val e = d * eMm
                        val fv = speed * 60
                        val fs = if (first || fv != f) " F${fv.roundToInt()}" else ""
                        first = false
                        line("G1 X${n(nx)} Y${n(ny)} E${n(e, 5)}$fs")
                        f = fv
                        eTotal += e; extruded += d
                        time += d / speed
                        addSeg(x, y, nx, ny, p.type.ordinal.toByte())
                        minX = min(minX, min(x, nx)); maxX = max(maxX, max(x, nx))
                        minY = min(minY, min(y, ny)); maxY = max(maxY, max(y, ny))
                        x = nx; y = ny
                    }
                    if (extruded > 0) time += speed / accel // one accel/decel per continuous path
                }
                layerEndTime[li] = time
                if (collectPreview) {
                    previews.add(LayerPreview(layer.z, segBuf.copyOf(segN * 4), typeBuf.copyOf(segN)))
                    segN = 0
                }
                progress((li + 1f) / layers.size)
            }
            end()
        }

        private fun header() {
            val st = prev?.stats()
            line(";FLAVOR:Marlin")
            line(";Generated with DK Slicer $version")
            line(";Model: $title")
            if (st != null) {
                line(";TIME:${st.timeSec.roundToInt()}")
                line(";Filament used: ${n(st.filamentMm / 1000.0, 4)}m")
                line(";Filament weight: ${n(st.filamentGrams, 2)}g")
                line(";MINX:${n(st.minX)} MINY:${n(st.minY)} MAXX:${n(st.maxX)} MAXY:${n(st.maxY)} MAXZ:${n(st.maxZ)}")
            }
            line(";Layer height: ${n(s.layerHeight)} First layer: ${n(s.firstLayerHeight)}")
            line(";LAYER_COUNT:${layers.size}")
            line(";Preset: ${s.presetName} nozzle ${s.nozzleTemp}C bed ${s.bedTemp}C infill ${s.infillPercent}% perimeters ${s.perimeters}")
            line(";Supports: none")
        }

        private fun start() {
            line("M140 S${s.bedTemp} ; bed")
            line("M104 S${s.nozzleTemp} ; nozzle (heats while bed heats)")
            line("M190 S${s.bedTemp} ; wait bed")
            line("M109 S${s.nozzleTemp} ; wait nozzle")
            line("G21 ; mm")
            line("G90 ; absolute XYZ")
            line("M83 ; relative E")
            line("M107")
            line("G28 ; home")
            line("G92 E0")
            if (s.purgeLine) {
                // purge line along the left edge, or the right edge if the model is close to the left
                val modelMinX = prev?.stats()?.minX ?: 50.0
                val px = if (modelMinX < 10.0) s.bedX - 3.0 else 3.0
                val px2 = if (modelMinX < 10.0) px - 0.4 else px + 0.4
                val e = ePerMm(0.3) * 1.2
                line("; purge line")
                line("G1 Z2 F600")
                line("G0 X${n(px)} Y20 F${(s.travelSpeed * 60).roundToInt()}")
                line("G1 Z0.3 F600")
                line("G1 X${n(px)} Y150 E${n(130 * e, 4)} F1200")
                line("G0 X${n(px2)} Y150 F3000")
                line("G1 X${n(px2)} Y40 E${n(110 * e, 4)} F1200")
                eTotal += 240 * e
                time += 240 / 20.0
                line("G1 Z1 F600")
                x = px2; y = 40.0; z = 1.0
                retract()
            }
        }

        private fun end() {
            line(";END")
            retract()
            val lift = min(z + 10.0, s.maxZ)
            line("G1 Z${n(lift)} F600")
            line("G0 X0 Y${n(min(200.0, s.bedY))} F3000 ; park")
            line("M104 S0")
            line("M140 S0")
            line("M107")
            line("M84")
            line("M73 P100 R0")
            line(";DK Slicer end")
        }
    }

    private fun bbox(a: LongArray): LongArray {
        var x0 = Long.MAX_VALUE; var y0 = Long.MAX_VALUE; var x1 = Long.MIN_VALUE; var y1 = Long.MIN_VALUE
        var i = 0
        while (i < a.size) { x0 = min(x0, a[i]); x1 = max(x1, a[i]); y0 = min(y0, a[i + 1]); y1 = max(y1, a[i + 1]); i += 2 }
        return longArrayOf(x0, y0, x1, y1)
    }

    /** True if the travel segment crosses any outline loop (endpoints on the loop do not count). */
    internal fun crosses(ax: Double, ay: Double, bx: Double, by: Double, loops: List<LongArray>, boxes: List<LongArray>): Boolean {
        val x1 = ax * 1000; val y1 = ay * 1000; val x2 = bx * 1000; val y2 = by * 1000
        val sx0 = min(x1, x2); val sx1 = max(x1, x2); val sy0 = min(y1, y2); val sy1 = max(y1, y2)
        for ((li, loop) in loops.withIndex()) {
            val b = boxes[li]
            if (sx1 < b[0] || sx0 > b[2] || sy1 < b[1] || sy0 > b[3]) continue
            val np = loop.size / 2
            for (i in 0 until np) {
                val j = if (i + 1 == np) 0 else i + 1
                val px = loop[i * 2].toDouble(); val py = loop[i * 2 + 1].toDouble()
                val qx = loop[j * 2].toDouble(); val qy = loop[j * 2 + 1].toDouble()
                if (max(px, qx) < sx0 || min(px, qx) > sx1 || max(py, qy) < sy0 || min(py, qy) > sy1) continue
                val rx = x2 - x1; val ry = y2 - y1; val sxv = qx - px; val syv = qy - py
                val den = rx * syv - ry * sxv
                if (den == 0.0) continue
                val t = ((px - x1) * syv - (py - y1) * sxv) / den
                val u = ((px - x1) * ry - (py - y1) * rx) / den
                if (t > 0.02 && t < 0.98 && u >= 0 && u <= 1) return true
            }
        }
        return false
    }
}
