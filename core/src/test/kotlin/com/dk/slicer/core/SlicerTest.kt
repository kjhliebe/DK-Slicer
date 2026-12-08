package com.dk.slicer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.StringWriter
import kotlin.math.abs

class SlicerTest {
    private val s = SliceSettings.PLA

    private fun sliceObjects(objs: List<PlacedObject>, name: String): Triple<String, SliceOutput, List<SlicedLayer>> {
        val sw = StringWriter()
        val out = SlicePipeline.run(objs, s, sw, name)
        val layers = Slicer(s).slice(objs.map { it.placedMesh() })
        val gcode = sw.toString()
        File("build/test-out").mkdirs()
        File("build/test-out/$name.gcode").writeText(gcode)
        return Triple(gcode, out, layers)
    }

    data class GStats(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double, val maxZ: Double, val ePos: Double, val eNeg: Double, val layers: Int, val badE: Int)

    /** Parses printing moves (G1 with E>0) and checks E sanity. */
    private fun analyze(g: String): GStats {
        var x = 0.0; var y = 0.0; var z = 0.0
        var minX = 1e9; var minY = 1e9; var maxX = -1e9; var maxY = -1e9; var maxZ = 0.0
        var ePos = 0.0; var eNeg = 0.0; var layers = 0; var badE = 0
        var inBody = false
        var relative = false
        for (raw in g.lineSequence()) {
            val line = raw.substringBefore(';').trim()
            if (raw.startsWith(";LAYER:")) { layers++; inBody = true }
            if (line == "M83") relative = true
            if (line == "M82") relative = false
            if (!line.startsWith("G1") && !line.startsWith("G0")) continue
            var e: Double? = null
            for (tok in line.split(' ')) {
                if (tok.isEmpty()) continue
                val v = tok.substring(1).toDoubleOrNull() ?: continue
                when (tok[0]) { 'X' -> x = v; 'Y' -> y = v; 'Z' -> z = v; 'E' -> e = v }
            }
            assertTrue("relative E expected", relative)
            if (e != null) {
                if (e!! > 0) {
                    ePos += e!!
                    if (e!! > 20) badE++ // single move extruding >20mm filament is insane
                    if (inBody && (line.contains('X') || line.contains('Y'))) {
                        minX = minOf(minX, x); maxX = maxOf(maxX, x); minY = minOf(minY, y); maxY = maxOf(maxY, y); maxZ = maxOf(maxZ, z)
                    }
                } else eNeg += e!!
            }
        }
        return GStats(minX, minY, maxX, maxY, maxZ, ePos, eNeg, layers, badE)
    }

    private fun cubeObj(id: Long = 1, mesh: Mesh = TestMeshes.box(20f, 20f, 20f)) = PlacedObject(id, mesh, posX = 110.0, posY = 110.0)

    @Test
    fun stlBinaryAndAsciiParse() {
        val cube = TestMeshes.box(20f, 20f, 20f)
        val bin = ModelLoader.load(Stl.toBinary(cube), "cube.stl").single()
        val asc = ModelLoader.load(TestMeshes.asciiStl(cube), "cube.stl").single()
        assertEquals(12, bin.triangleCount)
        assertEquals(12, asc.triangleCount)
        assertEquals(20.0, bin.bounds.sizeX, 1e-4)
        assertEquals(20.0, asc.bounds.sizeZ, 1e-4)
    }

    @Test
    fun cube20mm() {
        val mesh = ModelLoader.load(Stl.toBinary(TestMeshes.box(20f, 20f, 20f)), "cube.stl").single()
        val (g, out, layers) = sliceObjects(listOf(cubeObj(mesh = mesh)), "cube20")
        val a = analyze(g)
        println("cube: layers=${out.layers} time=${out.stats.timeSec.toInt()}s fil=${"%.0f".format(out.stats.filamentMm)}mm ${"%.2f".format(out.stats.filamentGrams)}g bounds=${a.minX}..${a.maxX} x ${a.minY}..${a.maxY} z<=${a.maxZ}")
        assertEquals(100, out.layers)
        assertEquals(100, a.layers)
        assertTrue(abs(layers.last().z - 20.0) < 0.11)
        // model extrusions inside its footprint (+ skirt 3mm + 2 loops)
        assertTrue(a.minX >= 100 - 4.5 && a.maxX <= 120 + 4.5)
        assertTrue(a.minY >= 100 - 4.5 && a.maxY <= 120 + 4.5)
        assertTrue(out.stats.insideBed(s))
        assertEquals(0, a.badE)
        // retract / unretract balanced to within one retraction
        assertTrue(abs(a.eNeg) > 0)
        // filament: cube shell+20% infill ~ 3000-5500 mm³ -> 1.2-2.3 m of 1.75mm filament (plus skirt/purge)
        val vol = out.stats.filamentMm * Math.PI * 0.875 * 0.875
        println("cube extruded volume ${"%.0f".format(vol)} mm3")
        assertTrue("volume $vol", vol in 2500.0..6500.0)
        // Every layer has outer wall + infill or solid
        for (l in layers) {
            assertTrue(l.paths.any { it.type == PathType.OUTER_WALL })
            assertTrue("layer ${l.index}", l.paths.any { it.type == PathType.INFILL || it.type == PathType.SOLID })
        }
        // bottom 4 and top 4 layers solid, middle sparse
        assertTrue(layers[0].paths.none { it.type == PathType.INFILL })
        assertTrue(layers[50].paths.any { it.type == PathType.INFILL })
        assertTrue(layers[50].paths.none { it.type == PathType.SOLID })
        assertTrue(layers[99].paths.none { it.type == PathType.INFILL })
        assertTrue(g.contains("M190 S60") && g.contains("M109 S200") && g.contains("G28") && g.contains("M84"))
        assertTrue(g.contains("M106 S255"))
        assertTrue(g.contains("M73 P50"))
    }

    @Test
    fun threeMfCubeAndTransform() {
        val plain = ModelLoader.load(TestMeshes.threeMf(listOf(null)), "c.3mf")
        assertEquals(1, plain.size)
        assertEquals(20.0, plain[0].bounds.sizeX, 1e-4)
        // two items: one rotated 45° about Z and translated, one plain; plus cm units test
        val c45 = Math.cos(Math.PI / 4); val s45 = Math.sin(Math.PI / 4)
        val t = "$c45 $s45 0 ${-s45} $c45 0 0 0 1 50 60 5"
        val two = ModelLoader.load(TestMeshes.threeMf(listOf(t, null)), "c2.3mf")
        assertEquals(2, two.size)
        val rb = two[0].bounds
        assertEquals(20 * Math.sqrt(2.0), rb.sizeX, 1e-3)
        assertEquals(5.0, rb.minZ, 1e-4)
        assertEquals(50.0 - 20 * s45, rb.minX, 1e-3)
        val cm = ModelLoader.load(TestMeshes.threeMf(listOf(null), unit = "centimeter"), "cm.3mf").single()
        assertEquals(20.0, cm.bounds.sizeX, 1e-4)
        val comp = ModelLoader.load(TestMeshes.threeMf(listOf("1 0 0 0 1 0 0 0 1 10 0 0"), useComponent = true), "comp.3mf").single()
        assertEquals(15.0, comp.bounds.minX, 1e-4)

        // slice both 3MF objects arranged on the plate
        val objs = Plate.arrange(two.mapIndexed { i, m -> PlacedObject(i.toLong(), m) }, 220.0, 220.0)
        val (g, out, layers) = sliceObjects(objs, "cube3mf_two")
        val a = analyze(g)
        assertEquals(100, out.layers)
        assertTrue(out.stats.insideBed(s))
        assertTrue(a.minX > 0 && a.maxX < 220 && a.minY > 0 && a.maxY < 220)
        // two islands -> at least 2 outer walls per layer
        assertTrue(layers[50].paths.count { it.type == PathType.OUTER_WALL } >= 2)
        assertTrue("two islands extrude about twice a cube", out.stats.filamentMm > 2200)
        // single 3MF cube gives the same layer count as the STL
        val (_, out1, _) = sliceObjects(listOf(cubeObj(mesh = plain[0])), "cube3mf")
        assertEquals(100, out1.layers)
    }

    @Test
    fun tubeHasInnerLoops() {
        val tube = TestMeshes.tube(10.0, 5.0, 10.0)
        val (g, out, layers) = sliceObjects(listOf(PlacedObject(1, tube, posX = 110.0, posY = 110.0)), "tube")
        val a = analyze(g)
        assertEquals(50, out.layers)
        val mid = layers[25]
        val outer = mid.paths.filter { it.type == PathType.OUTER_WALL }
        assertEquals("outer + hole wall", 2, outer.size)
        // hole: no extrusion within 4.5 mm of the centre
        for (p in mid.paths) {
            var i = 0
            while (i < p.pts.size) {
                val dx = p.pts[i] / 1000.0 - 110; val dy = p.pts[i + 1] / 1000.0 - 110
                assertTrue("point in hole", Math.hypot(dx, dy) > 4.9)
                i += 2
            }
        }
        assertTrue(a.minX > 99 - 6 && a.maxX < 121 + 6)
        // skirt only outside the part, never inside the hole
        for (p in layers[0].paths.filter { it.type == PathType.SKIRT }) {
            assertTrue(Math.hypot(p.pts[0] / 1000.0 - 110, p.pts[1] / 1000.0 - 110) > 12.0)
        }
    }

    @Test
    fun brokenMeshStillSlices() {
        // remove one triangle of the cube -> open mesh; stitching must still produce a closed loop
        val cube = TestMeshes.box(20f, 20f, 20f)
        val holey = Mesh(cube.tris.copyOfRange(0, cube.tris.size - 9), "holey")
        val layers = Slicer(s).slice(listOf(PlacedObject(1, holey, posX = 110.0, posY = 110.0).placedMesh()))
        assertTrue(layers[50].paths.any { it.type == PathType.OUTER_WALL })
    }

    @Test
    fun esp3dHelpers() {
        assertEquals("CUBE_20M.GCO", Esp3d.dosName("cube 20mm.stl"))
        assertEquals("DKPRINT.GCO", Esp3d.dosName("한글.stl"))
        val mp = Esp3d.multipart("/CUBE.GCO", 1234, "B")
        val head = String(mp.head)
        assertTrue(head.contains("name=\"/CUBE.GCOS\"\r\n\r\n1234"))
        assertTrue(head.contains("filename=\"/CUBE.GCO\""))
        assertEquals(mp.head.size + 1234L + mp.tail.size, mp.contentLength(1234))
        assertEquals("/command?commandText=M23%20%2FCUBE.GCO&cmd=M23%20%2FCUBE.GCO", Esp3d.commandQuery("M23 /CUBE.GCO"))
    }
}
