package com.dk.slicer.core

/** One object on the build plate. [source] is the mesh as loaded. */
data class PlacedObject(
    val id: Long,
    val source: Mesh,
    val scalePercent: Double = 100.0,
    val rotZDeg: Double = 0.0,
    val rotXQuarter: Int = 0,
    val rotYQuarter: Int = 0,
    val posX: Double = 110.0,
    val posY: Double = 110.0,
) {
    val name: String get() = source.name

    /** Orientation + scale only, centred on XY origin with min Z = 0. */
    fun orientedMesh(): Mesh {
        val b = source.bounds
        var m = Mat.translate(-b.centerX, -b.centerY, -(b.minZ + b.maxZ) / 2)
        m = Mat.mul(Mat.scale(scalePercent / 100.0), m)
        if (rotXQuarter % 4 != 0) m = Mat.mul(Mat.rotX(90.0 * rotXQuarter), m)
        if (rotYQuarter % 4 != 0) m = Mat.mul(Mat.rotY(90.0 * rotYQuarter), m)
        if (rotZDeg != 0.0) m = Mat.mul(Mat.rotZ(rotZDeg), m)
        val mesh = source.transformed(m)
        val nb = mesh.bounds
        return mesh.transformed(Mat.translate(-nb.centerX, -nb.centerY, -nb.minZ))
    }

    /** Final mesh in bed coordinates. */
    fun placedMesh(): Mesh = orientedMesh().let { it.transformed(Mat.translate(posX, posY, 0.0)) }
}

object Plate {
    /**
     * Shelf-packs objects (by their oriented footprints) and centres the group on the bed.
     * Returns copies with updated posX/posY.
     */
    fun arrange(objects: List<PlacedObject>, bedX: Double, bedY: Double, gap: Double = 6.0): List<PlacedObject> {
        if (objects.isEmpty()) return objects
        val sizes = objects.map { val b = it.orientedMesh().bounds; it to Pair(b.sizeX, b.sizeY) }
        val sorted = sizes.sortedByDescending { it.second.second }
        val placed = ArrayList<Triple<PlacedObject, Double, Double>>() // obj, centreX, centreY (layout space)
        var x = 0.0; var y = 0.0; var rowH = 0.0
        var maxW = 0.0
        val rowLimit = bedX
        for ((o, s) in sorted) {
            val (w, h) = s
            if (x > 0 && x + w > rowLimit) { x = 0.0; y += rowH + gap; rowH = 0.0 }
            placed.add(Triple(o, x + w / 2, y + h / 2))
            x += w + gap
            if (h > rowH) rowH = h
            if (x - gap > maxW) maxW = x - gap
        }
        val totalH = y + rowH
        val offX = (bedX - maxW) / 2
        val offY = (bedY - totalH) / 2
        val byId = placed.associate { it.first.id to (it.second + offX to it.third + offY) }
        return objects.map { o -> byId[o.id]!!.let { (cx, cy) -> o.copy(posX = cx, posY = cy) } }
    }

    fun bounds(objects: List<PlacedObject>): Bounds? =
        objects.map { it.placedMesh().bounds }.reduceOrNull { a, b -> a.union(b) }
}
