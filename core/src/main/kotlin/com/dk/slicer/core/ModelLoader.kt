package com.dk.slicer.core

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

class ModelFormatException(msg: String) : Exception(msg)

/** Loads STL (binary/ASCII) and 3MF files into meshes (mm). */
object ModelLoader {

    /** Returns one mesh per printable object. */
    fun load(bytes: ByteArray, fileName: String?): List<Mesh> {
        val base = (fileName ?: "model").substringAfterLast('/').substringBeforeLast('.')
        val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        val meshes = if (isZip || fileName?.lowercase()?.endsWith(".3mf") == true) {
            ThreeMf.parse(bytes, base)
        } else {
            listOf(Stl.parse(bytes, base))
        }
        val nonEmpty = meshes.filter { it.triangleCount > 0 }
        if (nonEmpty.isEmpty()) throw ModelFormatException("모델에 삼각형이 없습니다")
        return nonEmpty
    }
}

object Stl {
    fun parse(bytes: ByteArray, name: String = "model"): Mesh {
        if (bytes.size >= 84) {
            val n = ByteBuffer.wrap(bytes, 80, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            if (84L + n * 50L == bytes.size.toLong()) return parseBinary(bytes, n.toInt(), name)
        }
        val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.US_ASCII).trimStart()
        if (head.startsWith("solid", ignoreCase = true) && looksAscii(bytes)) return parseAscii(bytes, name)
        if (bytes.size >= 84) {
            // Binary with wrong size field / trailing bytes: trust the data length.
            val n = ((bytes.size - 84) / 50)
            if (n > 0) return parseBinary(bytes, n, name)
        }
        throw ModelFormatException("STL 형식을 인식할 수 없습니다")
    }

    private fun looksAscii(bytes: ByteArray): Boolean {
        val lim = minOf(bytes.size, 4096)
        for (i in 0 until lim) {
            val b = bytes[i].toInt() and 0xff
            if (b == 0 || (b < 9)) return false
        }
        return String(bytes, 0, lim, Charsets.US_ASCII).contains("facet", ignoreCase = true) || bytes.size < 4096
    }

    private fun parseBinary(bytes: ByteArray, n: Int, name: String): Mesh {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(n * 9)
        var p = 84
        for (t in 0 until n) {
            p += 12 // normal ignored
            for (k in 0 until 9) { out[t * 9 + k] = bb.getFloat(p); p += 4 }
            p += 2
        }
        return Mesh(sanitize(out), name)
    }

    private fun parseAscii(bytes: ByteArray, name: String): Mesh {
        val text = String(bytes, Charsets.US_ASCII)
        val list = FloatArrayBuilder()
        var idx = 0
        val len = text.length
        while (true) {
            val v = text.indexOf("vertex", idx, ignoreCase = true)
            if (v < 0) break
            var p = v + 6
            repeat(3) {
                while (p < len && text[p].isWhitespace()) p++
                val s = p
                while (p < len && !text[p].isWhitespace()) p++
                list.add(text.substring(s, p).toFloat())
            }
            idx = p
        }
        val arr = list.toArray()
        val usable = arr.size - arr.size % 9
        return Mesh(sanitize(arr.copyOf(usable)), name)
    }

    /** Removes triangles containing NaN/Inf. */
    internal fun sanitize(a: FloatArray): FloatArray {
        var bad = 0
        var t = 0
        while (t < a.size) { for (k in 0 until 9) if (!a[t + k].isFinite()) { bad++; break }; t += 9 }
        if (bad == 0) return a
        val out = FloatArray(a.size - bad * 9)
        var o = 0; t = 0
        while (t < a.size) {
            var ok = true
            for (k in 0 until 9) if (!a[t + k].isFinite()) ok = false
            if (ok) { System.arraycopy(a, t, out, o, 9); o += 9 }
            t += 9
        }
        return out
    }

    /** Writes a binary STL (used by tests and for exporting). */
    fun toBinary(mesh: Mesh): ByteArray {
        val n = mesh.triangleCount
        val bb = ByteBuffer.allocate(84 + n * 50).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(ByteArray(80)); bb.putInt(n)
        val t = mesh.tris
        for (i in 0 until n) {
            val o = i * 9
            val ux = t[o + 3] - t[o]; val uy = t[o + 4] - t[o + 1]; val uz = t[o + 5] - t[o + 2]
            val vx = t[o + 6] - t[o]; val vy = t[o + 7] - t[o + 1]; val vz = t[o + 8] - t[o + 2]
            var nx = uy * vz - uz * vy; var ny = uz * vx - ux * vz; var nz = ux * vy - uy * vx
            val l = Math.sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat().takeIf { it > 0 } ?: 1f
            nx /= l; ny /= l; nz /= l
            bb.putFloat(nx); bb.putFloat(ny); bb.putFloat(nz)
            for (k in 0 until 9) bb.putFloat(t[o + k])
            bb.putShort(0)
        }
        return bb.array()
    }
}

internal class FloatArrayBuilder(cap: Int = 1024) {
    private var a = FloatArray(cap)
    var size = 0; private set
    fun add(v: Float) { if (size == a.size) a = a.copyOf(a.size * 2); a[size++] = v }
    fun toArray(): FloatArray = a.copyOf(size)
}

internal class IntArrayBuilder(cap: Int = 1024) {
    private var a = IntArray(cap)
    var size = 0; private set
    fun add(v: Int) { if (size == a.size) a = a.copyOf(a.size * 2); a[size++] = v }
    operator fun get(i: Int) = a[i]
    fun toArray(): IntArray = a.copyOf(size)
}

/** Minimal 3MF core-spec reader (+ production-extension p:path components). */
object ThreeMf {
    private class Component(val objectId: String, val transform: DoubleArray, val path: String?)
    private class Obj(val id: String) {
        val verts = FloatArrayBuilder()
        val tris = IntArrayBuilder()
        val components = ArrayList<Component>()
        var name: String? = null
    }
    private class ModelFile(val unitScale: Double) {
        val objects = LinkedHashMap<String, Obj>()
        val items = ArrayList<Component>()
    }

    fun parse(bytes: ByteArray, baseName: String = "model"): List<Mesh> {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                if (!e.isDirectory) files["/" + e.name.trimStart('/').replace('\\', '/')] = zis.readBytes()
            }
        }
        val lower = files.keys.associateBy { it.lowercase() }
        fun get(path: String): ByteArray? {
            val p = "/" + path.trimStart('/')
            return files[p] ?: lower[p.lowercase()]?.let { files[it] }
        }
        // Root model from _rels/.rels, fallback 3D/3dmodel.model
        var rootPath = "/3D/3dmodel.model"
        get("_rels/.rels")?.let { rels ->
            val s = String(rels, Charsets.UTF_8)
            val m = Regex("<Relationship[^>]*Target=\"([^\"]+)\"[^>]*Type=\"[^\"]*3dmodel\"|<Relationship[^>]*Type=\"[^\"]*3dmodel\"[^>]*Target=\"([^\"]+)\"")
                .find(s)
            val t = m?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            if (t != null && get(t) != null) rootPath = "/" + t.trimStart('/')
        }
        if (get(rootPath) == null) {
            rootPath = files.keys.firstOrNull { it.lowercase().endsWith(".model") }
                ?: throw ModelFormatException("3MF 안에 3D 모델이 없습니다")
        }
        val cache = HashMap<String, ModelFile>()
        fun model(path: String): ModelFile? {
            val key = "/" + path.trimStart('/')
            return cache.getOrPut(key) { parseModel(get(key) ?: return null) }
        }
        val root = model(rootPath)!!

        val result = ArrayList<Mesh>()
        fun emit(mf: ModelFile, objId: String, xf: DoubleArray, out: FloatArrayBuilder, depth: Int) {
            if (depth > 32) return
            val o = mf.objects[objId] ?: return
            val v = o.verts.toArray()
            val ti = o.tris.toArray()
            val s = mf.unitScale
            var i = 0
            while (i + 2 < ti.size) {
                for (k in 0 until 3) {
                    val vi = ti[i + k]
                    if (vi * 3 + 2 >= v.size || vi < 0) continue
                    val x = v[vi * 3] * s; val y = v[vi * 3 + 1] * s; val z = v[vi * 3 + 2] * s
                    out.add((xf[0] * x + xf[1] * y + xf[2] * z + xf[3]).toFloat())
                    out.add((xf[4] * x + xf[5] * y + xf[6] * z + xf[7]).toFloat())
                    out.add((xf[8] * x + xf[9] * y + xf[10] * z + xf[11]).toFloat())
                }
                i += 3
            }
            for (c in o.components) {
                val cmf = if (c.path != null) model(c.path) ?: mf else mf
                // Component translation is in that file's units: scale it.
                val ct = c.transform.copyOf()
                val cs = cmf.unitScale
                ct[3] *= cs; ct[7] *= cs; ct[11] *= cs
                // Child geometry is scaled by its own file's unit inside emit(); keep parent translation units
                emit(cmf, c.objectId, Mat.mul(xf, ct), out, depth + 1)
            }
        }
        val items = if (root.items.isNotEmpty()) root.items else {
            val referenced = root.objects.values.flatMap { o -> o.components.map { it.objectId } }.toSet()
            root.objects.keys.filter { it !in referenced }.map { Component(it, Mat.identity(), null) }
        }
        for ((idx, it) in items.withIndex()) {
            val mf = if (it.path != null) model(it.path) ?: root else root
            val xf = it.transform.copyOf()
            xf[3] *= root.unitScale; xf[7] *= root.unitScale; xf[11] *= root.unitScale
            val out = FloatArrayBuilder()
            emit(mf, it.objectId, xf, out, 0)
            val arr = out.toArray()
            if (arr.size >= 9) {
                val nm = mf.objects[it.objectId]?.name?.takeIf { n -> n.isNotBlank() } ?: if (items.size > 1) "$baseName-${idx + 1}" else baseName
                // Undo winding flips from mirroring transforms.
                val mesh = Mesh(Stl.sanitize(arr.copyOf(arr.size - arr.size % 9)), nm)
                result.add(if (Mat.det3(xf) < 0) mesh.transformed(Mat.identity()).let { flipWinding(it) } else mesh)
            }
        }
        return result
    }

    private fun flipWinding(m: Mesh): Mesh {
        val t = m.tris.copyOf()
        var i = 0
        while (i < t.size) { for (k in 0 until 3) { val a = t[i + 3 + k]; t[i + 3 + k] = t[i + 6 + k]; t[i + 6 + k] = a }; i += 9 }
        return Mesh(t, m.name)
    }

    fun parseTransform(s: String?): DoubleArray {
        if (s.isNullOrBlank()) return Mat.identity()
        val v = s.trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }
        if (v.size != 12) return Mat.identity()
        // 3MF: row vector p' = p * M, M given as m00 m01 m02 m10 m11 m12 m20 m21 m22 m30 m31 m32
        return doubleArrayOf(
            v[0], v[3], v[6], v[9],
            v[1], v[4], v[7], v[10],
            v[2], v[5], v[8], v[11],
        )
    }

    private fun unitScale(u: String?): Double = when (u?.lowercase()) {
        "micron" -> 0.001
        "centimeter" -> 10.0
        "inch" -> 25.4
        "foot" -> 304.8
        "meter" -> 1000.0
        else -> 1.0
    }

    private fun parseModel(data: ByteArray): ModelFile {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newSAXParser()
        var mf: ModelFile? = null
        var cur: Obj? = null
        var objectsPending = ArrayList<Obj>()
        val handler = object : DefaultHandler() {
            fun attr(a: Attributes, name: String): String? {
                a.getValue("", name)?.let { return it }
                for (i in 0 until a.length) {
                    val ln = a.getLocalName(i).ifEmpty { a.getQName(i).substringAfter(':') }
                    if (ln == name) return a.getValue(i)
                }
                return null
            }
            override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                val ln = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: "")
                when (ln) {
                    "model" -> mf = ModelFile(unitScale(attr(a, "unit")))
                    "object" -> {
                        val id = attr(a, "id") ?: ""
                        cur = Obj(id).also { it.name = attr(a, "name"); objectsPending.add(it) }
                    }
                    "vertex" -> cur?.let {
                        it.verts.add(attr(a, "x")?.toFloatOrNull() ?: 0f)
                        it.verts.add(attr(a, "y")?.toFloatOrNull() ?: 0f)
                        it.verts.add(attr(a, "z")?.toFloatOrNull() ?: 0f)
                    }
                    "triangle" -> cur?.let {
                        val v1 = attr(a, "v1")?.toIntOrNull(); val v2 = attr(a, "v2")?.toIntOrNull(); val v3 = attr(a, "v3")?.toIntOrNull()
                        if (v1 != null && v2 != null && v3 != null) { it.tris.add(v1); it.tris.add(v2); it.tris.add(v3) }
                    }
                    "component" -> cur?.components?.add(
                        Component(attr(a, "objectid") ?: "", parseTransform(attr(a, "transform")), attr(a, "path"))
                    )
                    "item" -> {
                        if (mf == null) mf = ModelFile(1.0)
                        val pt = attr(a, "printable")
                        if (pt != "0") mf!!.items.add(Component(attr(a, "objectid") ?: "", parseTransform(attr(a, "transform")), attr(a, "path")))
                    }
                }
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val ln = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: "")
                if (ln == "object") cur = null
            }
        }
        parser.parse(ByteArrayInputStream(data), handler)
        val m = mf ?: ModelFile(1.0)
        for (o in objectsPending) m.objects[o.id] = o
        return m
    }
}
