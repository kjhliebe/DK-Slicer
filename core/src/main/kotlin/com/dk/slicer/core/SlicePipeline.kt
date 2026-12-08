package com.dk.slicer.core

import java.io.Writer

class SliceOutput(val stats: GCodeStats, val previews: List<LayerPreview>, val layers: Int)

/** Plate -> layers -> G-code, with a single 0..1 progress callback. */
object SlicePipeline {
    fun run(
        objects: List<PlacedObject>,
        settings: SliceSettings,
        out: Writer,
        title: String,
        version: String = "1.0",
        progress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): SliceOutput {
        val s = settings.validated()
        val meshes = objects.map { it.placedMesh() }
        val layers = Slicer(s).slice(meshes, { progress(it * 0.85f) }, isCancelled)
        val (stats, previews) = GCodeWriter(s, version).write(layers, out, title) { progress(0.85f + it * 0.15f) }
        return SliceOutput(stats, previews, layers.size)
    }
}
