package com.dk.slicer.core

import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Optional: slice a real model given by -Ddk.model=/path/file.stl (skipped otherwise). */
class ExternalModelTest {
    @Test
    fun sliceExternalModel() {
        val path = System.getProperty("dk.model") ?: System.getenv("DK_MODEL")
        assumeTrue(path != null && File(path).exists())
        val f = File(path!!)
        val t0 = System.currentTimeMillis()
        val meshes = ModelLoader.load(f.readBytes(), f.name)
        val t1 = System.currentTimeMillis()
        val objs = Plate.arrange(meshes.mapIndexed { i, m -> PlacedObject(i.toLong(), m) }, 220.0, 220.0)
        val out = File("build/test-out/${f.nameWithoutExtension}.gcode")
        out.parentFile.mkdirs()
        val res = out.bufferedWriter().use { SlicePipeline.run(objs, SliceSettings.PLA, it, f.name) }
        val t2 = System.currentTimeMillis()
        println("external ${f.name}: tris=${meshes.sumOf { it.triangleCount }} load=${t1 - t0}ms slice+gcode=${t2 - t1}ms layers=${res.layers} " +
            "time=${(res.stats.timeSec / 60).toInt()}min fil=${"%.2f".format(res.stats.filamentMm / 1000)}m ${"%.1f".format(res.stats.filamentGrams)}g " +
            "segs=${res.previews.sumOf { it.types.size }} gcode=${out.length() / 1024}KB")
        assertTrue(res.stats.insideBed(SliceSettings.PLA))
    }
}
