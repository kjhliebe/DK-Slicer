package com.dk.slicer.core

import clipper2.Clipper
import clipper2.core.ClipType
import clipper2.core.FillRule
import clipper2.core.Path64
import clipper2.core.Paths64
import clipper2.core.Point64
import clipper2.engine.Clipper64
import clipper2.engine.PolyPath64
import clipper2.engine.PolyTree64
import clipper2.offset.EndType
import clipper2.offset.JoinType
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

enum class PathType { SKIRT, OUTER_WALL, INNER_WALL, SOLID, INFILL }

/** A toolpath; [pts] = x0,y0,x1,y1,... in micrometres. Closed loops return to the first point. */
class ToolPath(val type: PathType, val pts: LongArray, val closed: Boolean) {
    val pointCount get() = pts.size / 2
}

class SlicedLayer(
    val index: Int,
    /** Top of the layer (nozzle height) in mm. */
    val z: Double,
    val height: Double,
    /** Ordered toolpaths. */
    val paths: List<ToolPath>,
    /** Layer outline (outer walls centre-line) used for retraction decisions. */
    val outline: List<LongArray>,
)

class SliceCancelledException : Exception("cancelled")

/**
 * Planar slicer: mesh -> closed loops -> regions -> perimeters / solid / sparse infill.
 * Coordinates inside the engine are integer micrometres (Clipper2).
 */
class Slicer(private val s: SliceSettings) {
    companion object {
        const val SCALE = 1000.0
        fun mm(v: Long) = v / SCALE
        fun um(v: Double) = (v * SCALE).roundToLong()
    }

    private val w = s.extrusionWidth

    fun layerZs(maxZ: Double): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>() // (top z, height)
        if (maxZ <= 0) return out
        out.add(s.firstLayerHeight to s.firstLayerHeight)
        if (maxZ > s.firstLayerHeight) {
            val n = floor((maxZ - s.firstLayerHeight) / s.layerHeight + 0.5).toInt()
            for (i in 1..n) out.add(s.firstLayerHeight + i * s.layerHeight to s.layerHeight)
        }
        return out
    }

    fun slice(
        meshes: List<Mesh>,
        progress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): List<SlicedLayer> {
        val maxZ = meshes.maxOfOrNull { it.bounds.maxZ } ?: 0.0
        val zs = layerZs(maxZ)
        val n = zs.size
        if (n == 0) return emptyList()
        val sliceZ = DoubleArray(n) { zs[it].first - zs[it].second / 2 }

        // 1) slice every mesh, union per layer
        val perMesh = meshes.mapIndexed { mi, m ->
            sliceMesh(m, sliceZ) { f -> progress(0.35f * (mi + f) / meshes.size); if (isCancelled()) throw SliceCancelledException() }
        }
        val regions = Array(n) { i ->
            val all = Paths64()
            for (pm in perMesh) all.addAll(pm[i])
            if (perMesh.size > 1) Clipper.Union(all, FillRule.NonZero) else all
        }
        progress(0.4f)

        // 2) infill areas and solid detection
        val perimDepth = um(s.perimeters * w - s.infillOverlapPercent / 100.0 * w).toDouble()
        val infillArea = Array(n) { i -> offset(regions[i], -perimDepth) }
        val solid = Array(n) { i ->
            if (isCancelled()) throw SliceCancelledException()
            progress(0.4f + 0.2f * i / n)
            val area = infillArea[i]
            if (area.isEmpty()) return@Array Paths64()
            if (i < s.bottomLayers || i + s.topLayers >= n) return@Array area
            var coveredAbove: Paths64? = null
            for (k in 1..s.topLayers) {
                coveredAbove = if (coveredAbove == null) regions[i + k] else Clipper.Intersect(coveredAbove, regions[i + k], FillRule.NonZero)
                if (coveredAbove.isEmpty()) break
            }
            var coveredBelow: Paths64? = null
            for (k in 1..s.bottomLayers) {
                coveredBelow = if (coveredBelow == null) regions[i - k] else Clipper.Intersect(coveredBelow, regions[i - k], FillRule.NonZero)
                if (coveredBelow.isEmpty()) break
            }
            val top = if (s.topLayers == 0) Paths64() else Clipper.Difference(area, coveredAbove ?: Paths64(), FillRule.NonZero)
            val bottom = if (s.bottomLayers == 0) Paths64() else Clipper.Difference(area, coveredBelow ?: Paths64(), FillRule.NonZero)
            var sol = Clipper.Union(top, bottom, FillRule.NonZero)
            // drop slivers thinner than one line, then grow a little to anchor into sparse infill
            sol = offset(offset(sol, -um(w * 0.5).toDouble()), um(w * 1.5).toDouble())
            Clipper.Intersect(sol, area, FillRule.NonZero)
        }

        // 3) per-layer toolpaths
        val layers = ArrayList<SlicedLayer>(n)
        var cx = 0L; var cy = 0L
        for (i in 0 until n) {
            if (isCancelled()) throw SliceCancelledException()
            progress(0.6f + 0.4f * i / n)
            val paths = ArrayList<ToolPath>()
            val outline = ArrayList<LongArray>()
            if (i == 0 && s.skirtLoops > 0 && regions[0].isNotEmpty()) {
                // outer contours only (holes would put skirt loops inside the part)
                val outers = Paths64(regions[0].filter { Clipper.IsPositive(it) })
                for (k in s.skirtLoops - 1 downTo 0) {
                    val d = um(s.skirtDistance + w / 2 + k * w).toDouble()
                    val loops = Clipper.InflatePaths(outers, d, JoinType.Round, EndType.Polygon, 2.0, 25.0)
                    for (p in loops) {
                        val tp = rotateToNearest(toArr(p), cx, cy)
                        paths.add(ToolPath(PathType.SKIRT, tp, true))
                        cx = tp[0]; cy = tp[1]
                    }
                }
            }
            val islands = splitIslands(regions[i])
            val remaining = islands.toMutableList()
            while (remaining.isNotEmpty()) {
                val idx = nearestIsland(remaining, cx, cy)
                val island = remaining.removeAt(idx)
                val res = islandPaths(island, i, solid[i], cx, cy, outline)
                paths.addAll(res)
                if (res.isNotEmpty()) {
                    val last = res.last()
                    if (last.closed) { cx = last.pts[0]; cy = last.pts[1] } else { cx = last.pts[last.pts.size - 2]; cy = last.pts[last.pts.size - 1] }
                }
            }
            layers.add(SlicedLayer(i, zs[i].first, zs[i].second, paths, outline))
        }
        progress(1f)
        return layers
    }

    // ---------------------------------------------------------------- island processing

    private fun islandPaths(island: Paths64, layer: Int, layerSolid: Paths64, sx: Long, sy: Long, outline: MutableList<LongArray>): List<ToolPath> {
        val out = ArrayList<ToolPath>()
        var cx = sx; var cy = sy
        val minArea = (um(w) * um(w)).toDouble() * 0.5
        val walls = ArrayList<List<LongArray>>()
        for (k in 0 until s.perimeters) {
            val d = -um(w / 2 + k * w).toDouble()
            val loops = Clipper.SimplifyPaths(offset(island, d, JoinType.Miter), 8.0, true)
            val kept = loops.filter { abs(Clipper.Area(it)) > minArea && it.size >= 3 }.map { toArr(it) }
            if (kept.isEmpty()) break
            walls.add(kept)
            if (k == 0) outline.addAll(kept)
        }
        // inner walls first, outer wall last (better surface/dimensions)
        for (k in walls.indices.reversed()) {
            val type = if (k == 0) PathType.OUTER_WALL else PathType.INNER_WALL
            val rest = walls[k].toMutableList()
            while (rest.isNotEmpty()) {
                var best = 0; var bd = Long.MAX_VALUE
                for ((j, l) in rest.withIndex()) {
                    val d = nearestVertexDist(l, cx, cy)
                    if (d < bd) { bd = d; best = j }
                }
                val loop = rotateToNearest(rest.removeAt(best), cx, cy)
                out.add(ToolPath(type, loop, true))
                cx = loop[0]; cy = loop[1]
            }
        }
        if (walls.size < s.perimeters) return out // too thin for infill

        val area = offset(island, -um(s.perimeters * w - s.infillOverlapPercent / 100.0 * w).toDouble())
        if (area.isEmpty()) return out
        val solidHere = if (layerSolid.isEmpty()) Paths64() else Clipper.Intersect(area, layerSolid, FillRule.NonZero)
        val sparse = if (solidHere.isEmpty()) area else Clipper.Difference(area, solidHere, FillRule.NonZero)
        val angle = if (layer % 2 == 0) 45.0 else -45.0
        if (solidHere.isNotEmpty()) {
            val lines = hatch(solidHere, w, angle)
            for (l in orderLines(lines, cx, cy)) { out.add(ToolPath(PathType.SOLID, l, false)); cx = l[l.size - 2]; cy = l[l.size - 1] }
        }
        if (sparse.isNotEmpty() && s.infillPercent > 0) {
            val spacing = if (s.infillPercent >= 100) w else w * 100.0 / s.infillPercent
            val type = if (s.infillPercent >= 100) PathType.SOLID else PathType.INFILL
            val lines = hatch(sparse, spacing, angle)
            for (l in orderLines(lines, cx, cy)) { out.add(ToolPath(type, l, false)); cx = l[l.size - 2]; cy = l[l.size - 1] }
        }
        return out
    }

    /** Parallel lines at [angleDeg] spaced [spacing] mm, clipped to [area]. Lines are globally aligned. */
    fun hatch(area: Paths64, spacing: Double, angleDeg: Double): List<LongArray> {
        val a = Math.toRadians(angleDeg)
        val c = cos(a); val sn = sin(a)
        // rotate area by -angle
        val rot = Paths64()
        var minX = Long.MAX_VALUE; var maxX = Long.MIN_VALUE; var minY = Long.MAX_VALUE; var maxY = Long.MIN_VALUE
        for (p in area) {
            val rp = Path64(p.size)
            for (pt in p) {
                val x = (pt.x * c + pt.y * sn).roundToLong()
                val y = (-pt.x * sn + pt.y * c).roundToLong()
                rp.add(Point64(x, y))
                minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
            }
            rot.add(rp)
        }
        if (rot.isEmpty()) return emptyList()
        val sp = um(spacing)
        val lines = Paths64()
        var y = floor(minY.toDouble() / sp).toLong() * sp + sp / 2
        while (y <= maxY) {
            if (y >= minY) lines.add(Path64(Point64(minX - 1000, y), Point64(maxX + 1000, y)))
            y += sp
        }
        if (lines.isEmpty()) return emptyList()
        val clipper = Clipper64()
        clipper.AddOpenSubject(lines)
        clipper.AddClip(rot)
        val closed = Paths64(); val open = Paths64()
        clipper.Execute(ClipType.Intersection, FillRule.NonZero, closed, open)
        val minLen = um(w)
        val res = ArrayList<LongArray>(open.size)
        for (p in open) {
            if (p.size < 2) continue
            val a0 = p[0]; val a1 = p[p.size - 1]
            if (hypot((a1.x - a0.x).toDouble(), (a1.y - a0.y).toDouble()) < minLen) continue
            res.add(longArrayOf(
                (a0.x * c - a0.y * sn).roundToLong(), (a0.x * sn + a0.y * c).roundToLong(),
                (a1.x * c - a1.y * sn).roundToLong(), (a1.x * sn + a1.y * c).roundToLong(),
            ))
        }
        return res
    }

    /** Greedy nearest-neighbour ordering, reversing lines when that is shorter. */
    private fun orderLines(lines: List<LongArray>, sx: Long, sy: Long): List<LongArray> {
        if (lines.isEmpty()) return lines
        val used = BooleanArray(lines.size)
        val out = ArrayList<LongArray>(lines.size)
        var cx = sx; var cy = sy
        repeat(lines.size) {
            var best = -1; var bestD = Double.MAX_VALUE; var rev = false
            for (j in lines.indices) {
                if (used[j]) continue
                val l = lines[j]
                val d0 = sq(l[0] - cx, l[1] - cy)
                val d1 = sq(l[l.size - 2] - cx, l[l.size - 1] - cy)
                if (d0 < bestD) { bestD = d0; best = j; rev = false }
                if (d1 < bestD) { bestD = d1; best = j; rev = true }
            }
            used[best] = true
            val l = if (rev) reversePts(lines[best]) else lines[best]
            out.add(l)
            cx = l[l.size - 2]; cy = l[l.size - 1]
        }
        return out
    }

    // ---------------------------------------------------------------- mesh slicing

    /** Returns, for each slice height, the EvenOdd-unioned polygons of this mesh. */
    fun sliceMesh(mesh: Mesh, sliceZ: DoubleArray, progress: (Float) -> Unit = {}): Array<Paths64> {
        val t = mesh.tris
        val nt = mesh.triangleCount
        val tmin = FloatArray(nt); val tmax = FloatArray(nt)
        for (i in 0 until nt) {
            val o = i * 9
            tmin[i] = min(t[o + 2], min(t[o + 5], t[o + 8]))
            tmax[i] = max(t[o + 2], max(t[o + 5], t[o + 8]))
        }
        val order = (0 until nt).sortedBy { tmin[it] }.toIntArray()
        var next = 0
        var active = IntArray(1024); var activeN = 0
        val result = Array(sliceZ.size) { Paths64() }
        val segs = SegmentBuffer()
        for (li in sliceZ.indices) {
            val z = sliceZ[li]
            while (next < nt && tmin[order[next]] <= z) {
                if (activeN == active.size) active = active.copyOf(activeN * 2)
                active[activeN++] = order[next++]
            }
            // drop finished triangles
            var w2 = 0
            for (k in 0 until activeN) { val ti = active[k]; if (tmax[ti] >= z) active[w2++] = ti }
            activeN = w2
            segs.clear()
            for (k in 0 until activeN) intersect(t, active[k] * 9, z, segs)
            val loops = stitch(segs)
            result[li] = if (loops.isEmpty()) loops else Clipper.SimplifyPaths(Clipper.Union(loops, FillRule.EvenOdd), 5.0, true)
            if (li % 8 == 0) progress(li.toFloat() / sliceZ.size)
        }
        return result
    }

    private class SegmentBuffer {
        var d = LongArray(4096); var n = 0
        fun clear() { n = 0 }
        fun add(x1: Long, y1: Long, x2: Long, y2: Long) {
            if (x1 == x2 && y1 == y2) return
            if ((n + 1) * 4 > d.size) d = d.copyOf(d.size * 2)
            val o = n * 4
            d[o] = x1; d[o + 1] = y1; d[o + 2] = x2; d[o + 3] = y2; n++
        }
    }

    private fun intersect(t: FloatArray, o: Int, z: Double, segs: SegmentBuffer) {
        val za = t[o + 2].toDouble(); val zb = t[o + 5].toDouble(); val zc = t[o + 8].toDouble()
        val aAbove = za >= z; val bAbove = zb >= z; val cAbove = zc >= z
        if (aAbove == bAbove && bAbove == cAbove) return
        // find the two crossing edges
        val px = DoubleArray(2); val py = DoubleArray(2); var k = 0
        fun edge(i: Int, j: Int) {
            // canonical order so shared edges produce identical points
            var p = i; var q = j
            val pz = t[o + p * 3 + 2]; val qz = t[o + q * 3 + 2]
            if (pz > qz || (pz == qz && (t[o + p * 3] > t[o + q * 3] || (t[o + p * 3] == t[o + q * 3] && t[o + p * 3 + 1] > t[o + q * 3 + 1])))) { p = j; q = i }
            val x1 = t[o + p * 3].toDouble(); val y1 = t[o + p * 3 + 1].toDouble(); val z1 = t[o + p * 3 + 2].toDouble()
            val x2 = t[o + q * 3].toDouble(); val y2 = t[o + q * 3 + 1].toDouble(); val z2 = t[o + q * 3 + 2].toDouble()
            val f = (z - z1) / (z2 - z1)
            px[k] = x1 + (x2 - x1) * f; py[k] = y1 + (y2 - y1) * f; k++
        }
        if (aAbove != bAbove) edge(0, 1)
        if (bAbove != cAbove) edge(1, 2)
        if (cAbove != aAbove && k < 2) edge(2, 0)
        if (k < 2) return
        // orient: outward normal on the right of the segment direction (CCW outer loops)
        val ux = t[o + 3] - t[o]; val uy = t[o + 4] - t[o + 1]; val uz = t[o + 5] - t[o + 2]
        val vx = t[o + 6] - t[o]; val vy = t[o + 7] - t[o + 1]; val vz = t[o + 8] - t[o + 2]
        val nx = (uy * vz - uz * vy).toDouble(); val ny = (uz * vx - ux * vz).toDouble()
        val dx = px[1] - px[0]; val dy = py[1] - py[0]
        val x1 = um(px[0]); val y1 = um(py[0]); val x2 = um(px[1]); val y2 = um(py[1])
        if (nx * dy - ny * dx >= 0) segs.add(x1, y1, x2, y2) else segs.add(x2, y2, x1, y1)
    }

    private fun key(x: Long, y: Long, cell: Long): Long {
        val cx = Math.floorDiv(x, cell); val cy = Math.floorDiv(y, cell)
        return (cx shl 32) xor (cy and 0xffffffffL)
    }

    /** Joins segments into closed loops, tolerating small gaps and flipped facets. */
    private fun stitch(sb: SegmentBuffer): Paths64 {
        val n = sb.n
        if (n == 0) return Paths64()
        val d = sb.d
        val cell = 64L // µm
        val startGrid = HashMap<Long, IntArrayBuilder>(n * 2)
        val endGrid = HashMap<Long, IntArrayBuilder>(n * 2)
        for (i in 0 until n) {
            startGrid.getOrPut(key(d[i * 4], d[i * 4 + 1], cell)) { IntArrayBuilder(2) }.add(i)
            endGrid.getOrPut(key(d[i * 4 + 2], d[i * 4 + 3], cell)) { IntArrayBuilder(2) }.add(i)
        }
        val used = BooleanArray(n)
        fun find(grid: HashMap<Long, IntArrayBuilder>, x: Long, y: Long, off: Int, tol: Long): Int {
            val gx = Math.floorDiv(x, cell); val gy = Math.floorDiv(y, cell)
            val r = (tol / cell + 1).toInt()
            var best = -1; var bd = (tol * tol).toDouble()
            for (ix in -r..r) for (iy in -r..r) {
                val b = grid[((gx + ix) shl 32) xor ((gy + iy) and 0xffffffffL)] ?: continue
                for (q in 0 until b.size) {
                    val si = b[q]
                    if (used[si]) continue
                    val dd = sq(d[si * 4 + off] - x, d[si * 4 + off + 1] - y)
                    if (dd <= bd) { bd = dd; best = si; if (dd == 0.0) return best }
                }
            }
            return best
        }
        val closed = Paths64()
        val open = ArrayList<LongArrayList>()
        val tol = 30L
        for (i in 0 until n) {
            if (used[i]) continue
            used[i] = true
            val loop = LongArrayList()
            loop.add(d[i * 4], d[i * 4 + 1]); loop.add(d[i * 4 + 2], d[i * 4 + 3])
            var ex = d[i * 4 + 2]; var ey = d[i * 4 + 3]
            val sx = d[i * 4]; val sy = d[i * 4 + 1]
            var isClosed = false
            var guard = 0
            while (guard++ < n + 1) {
                if (loop.size > 2 && sq(ex - sx, ey - sy) <= (tol * tol).toDouble()) { isClosed = true; break }
                var j = find(startGrid, ex, ey, 0, tol)
                if (j >= 0) {
                    used[j] = true; ex = d[j * 4 + 2]; ey = d[j * 4 + 3]; loop.add(ex, ey); continue
                }
                j = find(endGrid, ex, ey, 2, tol) // flipped facet
                if (j >= 0) {
                    used[j] = true; ex = d[j * 4]; ey = d[j * 4 + 1]; loop.add(ex, ey); continue
                }
                break
            }
            if (isClosed) { loop.removeLast(); if (loop.size >= 3) closed.add(loop.toPath()) } else open.add(loop)
        }
        // Repair open chains: connect chain ends to the nearest chain start (incl. itself) within 2 mm.
        if (open.isNotEmpty()) {
            val maxGap = 2000.0
            val chains = open.toMutableList()
            var merged = true
            while (merged && chains.isNotEmpty()) {
                merged = false
                var ci = 0
                while (ci < chains.size) {
                    val c = chains[ci]
                    val ex = c.x(c.size - 1); val ey = c.y(c.size - 1)
                    var best = -1; var bd = maxGap * maxGap
                    for ((k, o) in chains.withIndex()) {
                        val dd = sq(o.x(0) - ex, o.y(0) - ey)
                        if (dd < bd) { bd = dd; best = k }
                    }
                    if (best == ci) {
                        if (c.size >= 3) closed.add(c.toPath())
                        chains.removeAt(ci); merged = true; continue
                    } else if (best >= 0) {
                        val o = chains[best]
                        for (q in 0 until o.size) c.add(o.x(q), o.y(q))
                        chains.removeAt(best)
                        merged = true
                        if (best < ci) ci--
                        continue
                    }
                    ci++
                }
            }
            for (c in chains) if (c.size >= 3) closed.add(c.toPath()) // close whatever is left
        }
        return closed
    }

    // ---------------------------------------------------------------- helpers

    private fun offset(p: Paths64, delta: Double, jt: JoinType = JoinType.Miter): Paths64 {
        if (p.isEmpty()) return p
        return Clipper.InflatePaths(p, delta, jt, EndType.Polygon, 2.0, 25.0)
    }

    private fun splitIslands(region: Paths64): List<Paths64> {
        if (region.isEmpty()) return emptyList()
        val tree = PolyTree64()
        val c = Clipper64()
        c.AddSubject(region)
        c.Execute(ClipType.Union, FillRule.NonZero, tree)
        val out = ArrayList<Paths64>()
        fun visit(node: PolyPath64) {
            for (i in 0 until node.count) {
                val outer = node.get(i)
                val island = Paths64()
                island.add(outer.polygon)
                for (h in 0 until outer.count) {
                    val hole = outer.get(h)
                    island.add(hole.polygon)
                    visit(hole) // islands inside holes
                }
                out.add(island)
            }
        }
        visit(tree)
        return out
    }

    private fun nearestIsland(list: List<Paths64>, x: Long, y: Long): Int {
        var best = 0; var bd = Long.MAX_VALUE
        for ((i, isl) in list.withIndex()) {
            val p = isl[0]
            for (pt in p) { val d = sqL(pt.x - x, pt.y - y); if (d < bd) { bd = d; best = i } }
        }
        return best
    }

    private fun toArr(p: Path64): LongArray {
        val a = LongArray(p.size * 2)
        for ((i, pt) in p.withIndex()) { a[i * 2] = pt.x; a[i * 2 + 1] = pt.y }
        return a
    }

    private fun nearestVertexDist(a: LongArray, x: Long, y: Long): Long {
        var bd = Long.MAX_VALUE
        var i = 0
        while (i < a.size) { val d = sqL(a[i] - x, a[i + 1] - y); if (d < bd) bd = d; i += 2 }
        return bd
    }

    private fun rotateToNearest(a: LongArray, x: Long, y: Long): LongArray {
        var best = 0; var bd = Long.MAX_VALUE
        var i = 0
        while (i < a.size) { val d = sqL(a[i] - x, a[i + 1] - y); if (d < bd) { bd = d; best = i }; i += 2 }
        if (best == 0) return a
        val out = LongArray(a.size)
        System.arraycopy(a, best, out, 0, a.size - best)
        System.arraycopy(a, 0, out, a.size - best, best)
        return out
    }

    private fun reversePts(a: LongArray): LongArray {
        val out = LongArray(a.size)
        val n = a.size / 2
        for (i in 0 until n) { out[i * 2] = a[(n - 1 - i) * 2]; out[i * 2 + 1] = a[(n - 1 - i) * 2 + 1] }
        return out
    }

    private fun sq(dx: Long, dy: Long): Double = dx.toDouble() * dx + dy.toDouble() * dy
    private fun sqL(dx: Long, dy: Long): Long {
        val ax = abs(dx); val ay = abs(dy)
        if (ax > 2_000_000_000L || ay > 2_000_000_000L) return Long.MAX_VALUE / 2
        return dx * dx + dy * dy
    }
}

internal class LongArrayList {
    private var a = LongArray(64)
    var size = 0; private set // number of points
    fun add(x: Long, y: Long) {
        if ((size + 1) * 2 > a.size) a = a.copyOf(a.size * 2)
        a[size * 2] = x; a[size * 2 + 1] = y; size++
    }
    fun x(i: Int) = a[i * 2]
    fun y(i: Int) = a[i * 2 + 1]
    fun removeLast() { if (size > 0) size-- }
    fun toPath(): Path64 { val p = Path64(size); for (i in 0 until size) p.add(Point64(a[i * 2], a[i * 2 + 1])); return p }
}
