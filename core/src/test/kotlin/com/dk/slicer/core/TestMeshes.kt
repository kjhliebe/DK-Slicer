package com.dk.slicer.core

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object TestMeshes {
    /** Axis aligned box from (0,0,0) to (sx,sy,sz), outward CCW winding. */
    fun box(sx: Float, sy: Float, sz: Float, name: String = "cube"): Mesh {
        val v = arrayOf(
            floatArrayOf(0f, 0f, 0f), floatArrayOf(sx, 0f, 0f), floatArrayOf(sx, sy, 0f), floatArrayOf(0f, sy, 0f),
            floatArrayOf(0f, 0f, sz), floatArrayOf(sx, 0f, sz), floatArrayOf(sx, sy, sz), floatArrayOf(0f, sy, sz),
        )
        val f = boxFaces
        val out = FloatArray(f.size * 9)
        for ((i, t) in f.withIndex()) for (k in 0 until 3) for (c in 0 until 3) out[i * 9 + k * 3 + c] = v[t[k]][c]
        return Mesh(out, name)
    }

    val boxFaces = arrayOf(
        intArrayOf(0, 2, 1), intArrayOf(0, 3, 2), // bottom (normal -z)
        intArrayOf(4, 5, 6), intArrayOf(4, 6, 7), // top
        intArrayOf(0, 1, 5), intArrayOf(0, 5, 4), // front y=0
        intArrayOf(1, 2, 6), intArrayOf(1, 6, 5), // right
        intArrayOf(2, 3, 7), intArrayOf(2, 7, 6), // back
        intArrayOf(3, 0, 4), intArrayOf(3, 4, 7), // left
    )

    /** Tube (cylinder with a coaxial hole), centred at origin. */
    fun tube(rOut: Double, rIn: Double, h: Double, seg: Int = 64): Mesh {
        val tris = ArrayList<FloatArray>()
        fun p(r: Double, a: Int, z: Double) = floatArrayOf((r * cos(2 * PI * a / seg)).toFloat(), (r * sin(2 * PI * a / seg)).toFloat(), z.toFloat())
        fun tri(a: FloatArray, b: FloatArray, c: FloatArray) { tris.add(a + b + c) }
        for (i in 0 until seg) {
            val j = i + 1
            // outer wall (normal outward)
            tri(p(rOut, i, 0.0), p(rOut, j, 0.0), p(rOut, j, h)); tri(p(rOut, i, 0.0), p(rOut, j, h), p(rOut, i, h))
            // inner wall (normal inward to the hole)
            tri(p(rIn, i, 0.0), p(rIn, j, h), p(rIn, j, 0.0)); tri(p(rIn, i, 0.0), p(rIn, i, h), p(rIn, j, h))
            // top ring
            tri(p(rIn, i, h), p(rOut, i, h), p(rOut, j, h)); tri(p(rIn, i, h), p(rOut, j, h), p(rIn, j, h))
            // bottom ring
            tri(p(rIn, i, 0.0), p(rOut, j, 0.0), p(rOut, i, 0.0)); tri(p(rIn, i, 0.0), p(rIn, j, 0.0), p(rOut, j, 0.0))
        }
        val out = FloatArray(tris.size * 9)
        tris.forEachIndexed { i, t -> System.arraycopy(t, 0, out, i * 9, 9) }
        return Mesh(out, "tube")
    }

    fun asciiStl(m: Mesh): ByteArray {
        val sb = StringBuilder("solid test\n")
        for (i in 0 until m.triangleCount) {
            sb.append(" facet normal 0 0 0\n  outer loop\n")
            for (k in 0 until 3) sb.append("   vertex ${m.tris[i * 9 + k * 3]} ${m.tris[i * 9 + k * 3 + 1]} ${m.tris[i * 9 + k * 3 + 2]}\n")
            sb.append("  endloop\n endfacet\n")
        }
        sb.append("endsolid test\n")
        return sb.toString().toByteArray()
    }

    /** 3MF with one cube object (20mm) and build items given as transform strings (null = none). */
    fun threeMf(itemTransforms: List<String?>, unit: String = "millimeter", size: Float = 20f, useComponent: Boolean = false): ByteArray {
        val s = if (unit == "centimeter") size / 10 else size
        val verts = listOf(
            listOf(0f, 0f, 0f), listOf(s, 0f, 0f), listOf(s, s, 0f), listOf(0f, s, 0f),
            listOf(0f, 0f, s), listOf(s, 0f, s), listOf(s, s, s), listOf(0f, s, s),
        )
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>
<model unit="$unit" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">
 <resources>
  <object id="1" type="model" name="cube"><mesh><vertices>
""")
        for (v in verts) sb.append("   <vertex x=\"${v[0]}\" y=\"${v[1]}\" z=\"${v[2]}\"/>\n")
        sb.append("  </vertices><triangles>\n")
        for (f in boxFaces) sb.append("   <triangle v1=\"${f[0]}\" v2=\"${f[1]}\" v3=\"${f[2]}\"/>\n")
        sb.append("  </triangles></mesh></object>\n")
        val buildId = if (useComponent) {
            sb.append("  <object id=\"2\" type=\"model\"><components><component objectid=\"1\" transform=\"1 0 0 0 1 0 0 0 1 5 5 0\"/></components></object>\n")
            2
        } else 1
        sb.append(" </resources>\n <build>\n")
        for (t in itemTransforms) sb.append("  <item objectid=\"$buildId\"" + (if (t != null) " transform=\"$t\"" else "") + "/>\n")
        sb.append(" </build>\n</model>\n")
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            z.putNextEntry(ZipEntry("[Content_Types].xml")); z.write("""<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/></Types>""".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("_rels/.rels")); z.write("""<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Target="/3D/3dmodel.model" Id="rel0" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/></Relationships>""".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("3D/3dmodel.model")); z.write(sb.toString().toByteArray()); z.closeEntry()
        }
        return bos.toByteArray()
    }
}
