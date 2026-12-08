package com.dk.slicer.core

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Axis-aligned bounding box in mm. */
data class Bounds(
    val minX: Double, val minY: Double, val minZ: Double,
    val maxX: Double, val maxY: Double, val maxZ: Double,
) {
    val sizeX get() = maxX - minX
    val sizeY get() = maxY - minY
    val sizeZ get() = maxZ - minZ
    val centerX get() = (minX + maxX) / 2
    val centerY get() = (minY + maxY) / 2

    fun union(o: Bounds) = Bounds(
        min(minX, o.minX), min(minY, o.minY), min(minZ, o.minZ),
        max(maxX, o.maxX), max(maxY, o.maxY), max(maxZ, o.maxZ),
    )

    companion object {
        val EMPTY = Bounds(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    }
}

/**
 * Triangle soup. [tris] holds 9 floats per triangle: x0 y0 z0 x1 y1 z1 x2 y2 z2 (mm).
 */
class Mesh(val tris: FloatArray, val name: String = "model") {
    val triangleCount: Int get() = tris.size / 9

    val bounds: Bounds by lazy { computeBounds() }

    private fun computeBounds(): Bounds {
        if (tris.isEmpty()) return Bounds.EMPTY
        var nx = Double.MAX_VALUE; var ny = Double.MAX_VALUE; var nz = Double.MAX_VALUE
        var xx = -Double.MAX_VALUE; var xy = -Double.MAX_VALUE; var xz = -Double.MAX_VALUE
        var i = 0
        while (i < tris.size) {
            val x = tris[i].toDouble(); val y = tris[i + 1].toDouble(); val z = tris[i + 2].toDouble()
            if (x < nx) nx = x; if (x > xx) xx = x
            if (y < ny) ny = y; if (y > xy) xy = y
            if (z < nz) nz = z; if (z > xz) xz = z
            i += 3
        }
        return Bounds(nx, ny, nz, xx, xy, xz)
    }

    /** Applies a 3x4 affine matrix (row-major: m[0..2] row0 + m[3] tx, etc.). */
    fun transformed(m: DoubleArray, newName: String = name): Mesh {
        val out = FloatArray(tris.size)
        var i = 0
        while (i < tris.size) {
            val x = tris[i].toDouble(); val y = tris[i + 1].toDouble(); val z = tris[i + 2].toDouble()
            out[i] = (m[0] * x + m[1] * y + m[2] * z + m[3]).toFloat()
            out[i + 1] = (m[4] * x + m[5] * y + m[6] * z + m[7]).toFloat()
            out[i + 2] = (m[8] * x + m[9] * y + m[10] * z + m[11]).toFloat()
            i += 3
        }
        // A mirroring matrix flips triangle winding; restore it so normals stay outward.
        if (Mat.det3(m) < 0) {
            var t = 0
            while (t < out.size) {
                for (k in 0 until 3) {
                    val a = out[t + 3 + k]; out[t + 3 + k] = out[t + 6 + k]; out[t + 6 + k] = a
                }
                t += 9
            }
        }
        return Mesh(out, newName)
    }

    companion object {
        fun merge(meshes: List<Mesh>, name: String = "merged"): Mesh {
            val total = meshes.sumOf { it.tris.size }
            val out = FloatArray(total)
            var o = 0
            for (m in meshes) { System.arraycopy(m.tris, 0, out, o, m.tris.size); o += m.tris.size }
            return Mesh(out, name)
        }
    }
}

/** 3x4 affine matrices stored row-major in a DoubleArray(12). */
object Mat {
    fun identity() = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
    fun translate(x: Double, y: Double, z: Double) = doubleArrayOf(1.0, 0.0, 0.0, x, 0.0, 1.0, 0.0, y, 0.0, 0.0, 1.0, z)
    fun scale(s: Double) = doubleArrayOf(s, 0.0, 0.0, 0.0, 0.0, s, 0.0, 0.0, 0.0, 0.0, s, 0.0)
    fun rotZ(deg: Double): DoubleArray {
        val r = Math.toRadians(deg); val c = cos(r); val s = sin(r)
        return doubleArrayOf(c, -s, 0.0, 0.0, s, c, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
    }
    fun rotX(deg: Double): DoubleArray {
        val r = Math.toRadians(deg); val c = cos(r); val s = sin(r)
        return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, c, -s, 0.0, 0.0, s, c, 0.0)
    }
    fun rotY(deg: Double): DoubleArray {
        val r = Math.toRadians(deg); val c = cos(r); val s = sin(r)
        return doubleArrayOf(c, 0.0, s, 0.0, 0.0, 1.0, 0.0, 0.0, -s, 0.0, c, 0.0)
    }
    /** a * b (apply b first, then a). */
    fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(12)
        for (row in 0 until 3) {
            for (col in 0 until 4) {
                var v = 0.0
                for (k in 0 until 3) v += a[row * 4 + k] * b[k * 4 + col]
                if (col == 3) v += a[row * 4 + 3]
                r[row * 4 + col] = v
            }
        }
        return r
    }
    fun det3(m: DoubleArray): Double =
        m[0] * (m[5] * m[10] - m[6] * m[9]) - m[1] * (m[4] * m[10] - m[6] * m[8]) + m[2] * (m[4] * m[9] - m[5] * m[8])
}
