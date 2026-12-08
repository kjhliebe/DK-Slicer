package com.dk.slicer

import android.content.Context
import com.dk.slicer.core.SliceSettings

data class PrinterPrefs(
    val ip: String = "192.168.0.1",
    val uploadPath: String = "/upload",
    val printAfterUpload: Boolean = false,
)

/** Persists slicer + printer settings in SharedPreferences. */
class SettingsStore(context: Context) {
    private val p = context.getSharedPreferences("dk_slicer", Context.MODE_PRIVATE)

    fun loadSettings(): SliceSettings {
        val d = SliceSettings.PLA
        if (!p.contains("layerHeight")) return d
        fun dbl(k: String, def: Double) = p.getFloat(k, def.toFloat()).toDouble().let { Math.round(it * 1000.0) / 1000.0 }
        fun int(k: String, def: Int) = p.getInt(k, def)
        return SliceSettings(
            presetName = p.getString("presetName", d.presetName) ?: d.presetName,
            filamentDensity = dbl("filamentDensity", d.filamentDensity),
            layerHeight = dbl("layerHeight", d.layerHeight),
            firstLayerHeight = dbl("firstLayerHeight", d.firstLayerHeight),
            extrusionWidth = dbl("extrusionWidth", d.extrusionWidth),
            perimeters = int("perimeters", d.perimeters),
            topLayers = int("topLayers", d.topLayers),
            bottomLayers = int("bottomLayers", d.bottomLayers),
            infillPercent = int("infillPercent", d.infillPercent),
            printSpeed = dbl("printSpeed", d.printSpeed),
            perimeterSpeed = dbl("perimeterSpeed", d.perimeterSpeed),
            firstLayerSpeed = dbl("firstLayerSpeed", d.firstLayerSpeed),
            travelSpeed = dbl("travelSpeed", d.travelSpeed),
            nozzleTemp = int("nozzleTemp", d.nozzleTemp),
            bedTemp = int("bedTemp", d.bedTemp),
            retractLength = dbl("retractLength", d.retractLength),
            retractSpeed = dbl("retractSpeed", d.retractSpeed),
            zHop = dbl("zHop", d.zHop),
            skirtLoops = int("skirtLoops", d.skirtLoops),
            skirtDistance = dbl("skirtDistance", d.skirtDistance),
            fanPercent = int("fanPercent", d.fanPercent),
            fanFromLayer = int("fanFromLayer", d.fanFromLayer),
            purgeLine = p.getBoolean("purgeLine", d.purgeLine),
            extrusionMultiplier = dbl("extrusionMultiplier", d.extrusionMultiplier),
        )
    }

    fun saveSettings(s: SliceSettings) {
        p.edit().apply {
            putString("presetName", s.presetName)
            putFloat("filamentDensity", s.filamentDensity.toFloat())
            putFloat("layerHeight", s.layerHeight.toFloat())
            putFloat("firstLayerHeight", s.firstLayerHeight.toFloat())
            putFloat("extrusionWidth", s.extrusionWidth.toFloat())
            putInt("perimeters", s.perimeters)
            putInt("topLayers", s.topLayers)
            putInt("bottomLayers", s.bottomLayers)
            putInt("infillPercent", s.infillPercent)
            putFloat("printSpeed", s.printSpeed.toFloat())
            putFloat("perimeterSpeed", s.perimeterSpeed.toFloat())
            putFloat("firstLayerSpeed", s.firstLayerSpeed.toFloat())
            putFloat("travelSpeed", s.travelSpeed.toFloat())
            putInt("nozzleTemp", s.nozzleTemp)
            putInt("bedTemp", s.bedTemp)
            putFloat("retractLength", s.retractLength.toFloat())
            putFloat("retractSpeed", s.retractSpeed.toFloat())
            putFloat("zHop", s.zHop.toFloat())
            putInt("skirtLoops", s.skirtLoops)
            putFloat("skirtDistance", s.skirtDistance.toFloat())
            putInt("fanPercent", s.fanPercent)
            putInt("fanFromLayer", s.fanFromLayer)
            putBoolean("purgeLine", s.purgeLine)
            putFloat("extrusionMultiplier", s.extrusionMultiplier.toFloat())
        }.apply()
    }

    fun loadPrinter() = PrinterPrefs(
        ip = p.getString("printerIp", "192.168.0.1") ?: "192.168.0.1",
        uploadPath = p.getString("uploadPath", "/upload") ?: "/upload",
        printAfterUpload = p.getBoolean("printAfterUpload", false),
    )

    fun savePrinter(pr: PrinterPrefs) {
        p.edit().putString("printerIp", pr.ip).putString("uploadPath", pr.uploadPath)
            .putBoolean("printAfterUpload", pr.printAfterUpload).apply()
    }
}
