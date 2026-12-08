package com.dk.slicer.core

/** All values in mm, mm/s, °C, % unless noted. Defaults = Anet A8 + PLA. */
data class SliceSettings(
    val presetName: String = "PLA",
    // Machine
    val bedX: Double = 220.0,
    val bedY: Double = 220.0,
    val maxZ: Double = 240.0,
    val nozzle: Double = 0.4,
    val filamentDiameter: Double = 1.75,
    val filamentDensity: Double = 1.24, // g/cm3
    // Layers
    val layerHeight: Double = 0.2,
    val firstLayerHeight: Double = 0.25,
    val extrusionWidth: Double = 0.45,
    val perimeters: Int = 2,
    val topLayers: Int = 4,
    val bottomLayers: Int = 4,
    val infillPercent: Int = 20,
    val infillOverlapPercent: Int = 15,
    // Speeds (mm/s)
    val printSpeed: Double = 50.0,
    val perimeterSpeed: Double = 40.0,
    val firstLayerSpeed: Double = 20.0,
    val travelSpeed: Double = 120.0,
    // Temperatures
    val nozzleTemp: Int = 200,
    val bedTemp: Int = 60,
    // Retraction
    val retractLength: Double = 4.0,
    val retractSpeed: Double = 40.0,
    val zHop: Double = 0.0,
    val retractMinTravel: Double = 1.5,
    // Skirt
    val skirtLoops: Int = 2,
    val skirtDistance: Double = 3.0,
    // Cooling
    val fanPercent: Int = 100,
    val fanFromLayer: Int = 2, // 1-based layer number
    // Misc
    val purgeLine: Boolean = true,
    val extrusionMultiplier: Double = 1.0,
) {
    fun validated(): SliceSettings = copy(
        layerHeight = layerHeight.coerceIn(0.05, 0.32),
        firstLayerHeight = firstLayerHeight.coerceIn(0.1, 0.4),
        extrusionWidth = extrusionWidth.coerceIn(0.3, 0.8),
        perimeters = perimeters.coerceIn(1, 10),
        topLayers = topLayers.coerceIn(0, 20),
        bottomLayers = bottomLayers.coerceIn(0, 20),
        infillPercent = infillPercent.coerceIn(0, 100),
        printSpeed = printSpeed.coerceIn(5.0, 200.0),
        perimeterSpeed = perimeterSpeed.coerceIn(5.0, 200.0),
        firstLayerSpeed = firstLayerSpeed.coerceIn(5.0, 100.0),
        travelSpeed = travelSpeed.coerceIn(10.0, 300.0),
        nozzleTemp = nozzleTemp.coerceIn(0, 275),
        bedTemp = bedTemp.coerceIn(0, 110),
        retractLength = retractLength.coerceIn(0.0, 10.0),
        retractSpeed = retractSpeed.coerceIn(5.0, 100.0),
        zHop = zHop.coerceIn(0.0, 2.0),
        skirtLoops = skirtLoops.coerceIn(0, 10),
        skirtDistance = skirtDistance.coerceIn(0.5, 20.0),
        fanPercent = fanPercent.coerceIn(0, 100),
        fanFromLayer = fanFromLayer.coerceIn(1, 100),
        extrusionMultiplier = extrusionMultiplier.coerceIn(0.5, 1.5),
    )

    companion object {
        val PLA = SliceSettings()
        val PETG = SliceSettings(
            presetName = "PETG",
            filamentDensity = 1.27,
            nozzleTemp = 235,
            bedTemp = 80,
            printSpeed = 40.0,
            perimeterSpeed = 35.0,
            firstLayerSpeed = 20.0,
            retractLength = 4.0,
            retractSpeed = 30.0,
            fanPercent = 50,
            fanFromLayer = 3,
        )
        val presets = listOf(PLA, PETG)
    }
}
