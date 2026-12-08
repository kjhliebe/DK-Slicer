package com.dk.slicer

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dk.slicer.core.Esp3d
import com.dk.slicer.core.GCodeStats
import com.dk.slicer.core.LayerPreview
import com.dk.slicer.core.ModelLoader
import com.dk.slicer.core.PlacedObject
import com.dk.slicer.core.Plate
import com.dk.slicer.core.SliceCancelledException
import com.dk.slicer.core.SlicePipeline
import com.dk.slicer.core.SliceSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SliceUiResult(
    val file: File,
    val stats: GCodeStats,
    val previews: List<LayerPreview>,
    val name: String,
    val settings: SliceSettings,
)

/** Shown as a dialog when an upload could not be confirmed on the SD card. Printing was not started. */
data class UploadIssue(
    val notOnCard: Boolean,   // true: listing shows the file missing / wrong size; false: could not check
    val detail: String,
    val sdPath: String,
    val wantedPrint: Boolean,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val printer = PrinterClient(app)

    var objects by mutableStateOf<List<PlacedObject>>(emptyList()); private set
    var selectedId by mutableStateOf<Long?>(null)
    var settings by mutableStateOf(store.loadSettings()); private set
    var printerPrefs by mutableStateOf(store.loadPrinter()); private set

    var busyText by mutableStateOf<String?>(null); private set
    var sliceProgress by mutableStateOf<Float?>(null); private set
    var result by mutableStateOf<SliceUiResult?>(null); private set
    var uploadProgress by mutableStateOf<Float?>(null); private set
    var uploadName by mutableStateOf("")
    var message by mutableStateOf<String?>(null)
    var uploadIssue by mutableStateOf<UploadIssue?>(null)

    private var nextId = 1L
    private var sliceJob: Job? = null
    private var uploadJob: Job? = null

    val selected: PlacedObject? get() = objects.firstOrNull { it.id == selectedId }

    // ------------------------------------------------------------------ import

    fun importUri(uri: Uri) {
        viewModelScope.launch {
            busyText = "모델 불러오는 중…"
            try {
                val (name, meshes) = withContext(Dispatchers.IO) {
                    val cr = getApplication<Application>().contentResolver
                    val name = runCatching {
                        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0) else null
                        }
                    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "model.stl"
                    val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: error("파일을 열 수 없습니다")
                    name to withContext(Dispatchers.Default) { ModelLoader.load(bytes, name) }
                }
                val added = meshes.map { PlacedObject(nextId++, it) }
                val all = Plate.arrange(objects + added, settings.bedX, settings.bedY)
                objects = all
                selectedId = added.first().id
                invalidate()
                if (uploadName.isBlank()) uploadName = Esp3d.dosName(name)
                val b = added.first().placedMesh().bounds
                message = "$name 불러옴 (${meshes.size}개 객체, ${fmt(b.sizeX)}×${fmt(b.sizeY)}×${fmt(b.sizeZ)} mm)"
                checkFits()
            } catch (e: Throwable) {
                message = "불러오기 실패: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busyText = null
            }
        }
    }

    // ------------------------------------------------------------------ plate edits

    private fun update(id: Long, f: (PlacedObject) -> PlacedObject) {
        objects = objects.map { if (it.id == id) f(it) else it }
        invalidate()
    }

    private fun keepOnBed(o: PlacedObject): PlacedObject {
        // re-centre around current position; objects may need re-arranging after size changes
        return o
    }

    fun setScale(pct: Double) = selected?.let { s -> update(s.id) { keepOnBed(it.copy(scalePercent = pct.coerceIn(1.0, 2000.0))) }; checkFits() }
    fun rotateZ(delta: Double) = selected?.let { s -> update(s.id) { it.copy(rotZDeg = ((it.rotZDeg + delta) % 360 + 360) % 360) } }
    fun setRotZ(deg: Double) = selected?.let { s -> update(s.id) { it.copy(rotZDeg = deg) } }
    fun rotateX90() = selected?.let { s -> update(s.id) { it.copy(rotXQuarter = (it.rotXQuarter + 1) % 4) }; checkFits() }
    fun rotateY90() = selected?.let { s -> update(s.id) { it.copy(rotYQuarter = (it.rotYQuarter + 1) % 4) }; checkFits() }
    fun resetSelected() = selected?.let { s -> update(s.id) { it.copy(scalePercent = 100.0, rotZDeg = 0.0, rotXQuarter = 0, rotYQuarter = 0) } }
    fun moveSelected(dx: Double, dy: Double) = selected?.let { s -> update(s.id) { it.copy(posX = it.posX + dx, posY = it.posY + dy) } }

    fun duplicateSelected() {
        val s = selected ?: return
        val copy = s.copy(id = nextId++)
        objects = Plate.arrange(objects + copy, settings.bedX, settings.bedY)
        selectedId = copy.id
        invalidate(); checkFits()
    }

    fun deleteSelected() {
        val s = selected ?: return
        objects = objects.filter { it.id != s.id }
        selectedId = objects.firstOrNull()?.id
        invalidate()
    }

    fun clearPlate() { objects = emptyList(); selectedId = null; invalidate() }

    fun arrange() {
        objects = Plate.arrange(objects, settings.bedX, settings.bedY)
        invalidate(); checkFits()
    }

    private fun checkFits() {
        val b = Plate.bounds(objects) ?: return
        if (b.minX < 0 || b.minY < 0 || b.maxX > settings.bedX || b.maxY > settings.bedY)
            message = "⚠ 모델이 베드(${settings.bedX.toInt()}×${settings.bedY.toInt()})를 벗어납니다. 크기를 줄이거나 자동 배치하세요."
        else if (b.maxZ > settings.maxZ) message = "⚠ 모델 높이가 ${settings.maxZ.toInt()} mm를 넘습니다."
    }

    private fun invalidate() {
        sliceJob?.cancel()
        sliceProgress = null
        result = null
    }

    // ------------------------------------------------------------------ settings

    fun updateSettings(s: SliceSettings) {
        settings = s
        store.saveSettings(s)
        result = null
    }

    fun applyPreset(p: SliceSettings) = updateSettings(p)

    fun updatePrinter(p: PrinterPrefs) {
        printerPrefs = p
        store.savePrinter(p)
    }

    // ------------------------------------------------------------------ slicing

    fun slice() {
        if (objects.isEmpty()) { message = "먼저 모델을 불러오세요"; return }
        val b = Plate.bounds(objects)
        if (b != null && (b.minX < 0 || b.minY < 0 || b.maxX > settings.bedX || b.maxY > settings.bedY || b.maxZ > settings.maxZ)) {
            message = "⚠ 모델이 출력 영역을 벗어나 슬라이스할 수 없습니다"; return
        }
        sliceJob?.cancel()
        val objs = objects
        val s = settings.validated()
        val title = objs.joinToString("+") { it.name }.take(60)
        sliceProgress = 0f
        result = null
        sliceJob = viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val file = File(ctx.cacheDir, "dk_slice.gcode")
                var lastShown = -1
                val out = withContext(Dispatchers.Default) {
                    file.bufferedWriter(Charsets.US_ASCII, 1 shl 16).use { w ->
                        SlicePipeline.run(objs, s, w, title, BuildConfig.VERSION_NAME, progress = { p ->
                            val pct = (p * 100).toInt()
                            if (pct != lastShown) {
                                lastShown = pct
                                viewModelScope.launch(Dispatchers.Main) { if (sliceProgress != null) sliceProgress = p }
                            }
                        }, isCancelled = { !isActive })
                    }
                }
                result = SliceUiResult(file, out.stats, out.previews, title, s)
                if (uploadName.isBlank()) uploadName = Esp3d.dosName(objs.first().name)
                message = if (out.stats.insideBed(s)) "슬라이스 완료: ${out.layers}레이어" else "⚠ 슬라이스 완료, 그러나 경로가 베드를 벗어납니다"
            } catch (e: SliceCancelledException) {
                // ignored
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                message = "슬라이스 실패: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                sliceProgress = null
            }
        }
    }

    fun cancelSlice() { sliceJob?.cancel(); sliceProgress = null }

    // ------------------------------------------------------------------ output

    fun saveTo(uri: Uri) {
        val r = result ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        r.file.inputStream().use { it.copyTo(out, 1 shl 16) }
                    } ?: error("저장 위치를 열 수 없습니다")
                }
                message = "G-code 저장 완료"
            } catch (e: Throwable) {
                message = "저장 실패: ${e.message}"
            }
        }
    }

    fun suggestedFileName(): String {
        val base = objects.firstOrNull()?.name ?: "print"
        val clean = base.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        return "${clean}_${settings.presetName}_${fmt(settings.layerHeight)}mm.gcode"
    }

    fun sendToPrinter() {
        val r = result ?: run { message = "먼저 슬라이스하세요"; return }
        if (uploadJob?.isActive == true) return
        val name = Esp3d.dosName(uploadName.ifBlank { r.name })
        uploadName = name
        val pr = printerPrefs
        uploadProgress = 0f
        uploadJob = viewModelScope.launch {
            try {
                val out = printer.upload(pr.ip, pr.uploadPath, r.file, name, pr.printAfterUpload) { p ->
                    viewModelScope.launch(Dispatchers.Main) { if (uploadProgress != null) uploadProgress = p }
                }
                when (out) {
                    is UploadOutcome.Verified -> message = "업로드·SD카드 확인 완료: ${out.sdPath} (${out.sizeText})" +
                        if (out.printStarted) " · 출력 시작" else ""
                    is UploadOutcome.NotOnCard -> uploadIssue = UploadIssue(true, out.detail, out.sdPath, pr.printAfterUpload)
                    is UploadOutcome.Unverified -> uploadIssue = UploadIssue(false, out.detail, out.sdPath, pr.printAfterUpload)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                message = "전송 취소됨"
            } catch (e: Throwable) {
                message = "전송 실패: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                uploadProgress = null
            }
        }
    }

    fun cancelUpload() { uploadJob?.cancel() }

    fun dismissUploadIssue() { uploadIssue = null }

    fun retryUpload() { uploadIssue = null; sendToPrinter() }

    /** Only offered when the SD listing could not be checked: the user chose to print anyway. */
    fun startPrintAnyway() {
        val issue = uploadIssue ?: return
        uploadIssue = null
        val pr = printerPrefs
        viewModelScope.launch {
            busyText = "출력 시작 명령 보내는 중…"
            message = try { printer.startPrint(pr.ip, issue.sdPath); "출력 시작 명령 전송: ${issue.sdPath}" }
                catch (e: Throwable) { "출력 시작 실패: ${e.message ?: e.javaClass.simpleName}" }
            busyText = null
        }
    }

    fun testConnection() {
        val pr = printerPrefs
        viewModelScope.launch {
            busyText = "프린터 연결 확인 중…"
            message = try { "연결 성공: " + printer.test(pr.ip).take(160) } catch (e: Throwable) { "연결 실패: ${e.message ?: e.javaClass.simpleName}" }
            busyText = null
        }
    }

    fun sendCommand(cmd: String) {
        val pr = printerPrefs
        viewModelScope.launch {
            message = try { printer.command(pr.ip, cmd); "명령 전송: $cmd" } catch (e: Throwable) { "명령 실패: ${e.message}" }
        }
    }

    companion object {
        fun fmt(v: Double): String = if (v == Math.floor(v)) v.toInt().toString() else String.format(java.util.Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    }
}
