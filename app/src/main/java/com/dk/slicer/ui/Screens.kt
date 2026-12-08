package com.dk.slicer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dk.slicer.AppViewModel
import com.dk.slicer.AppViewModel.Companion.fmt
import com.dk.slicer.core.Esp3d
import com.dk.slicer.core.SliceSettings
import kotlin.math.roundToInt

val Accent = Color(0xFFFF7A1A)

private val DkColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF1A0E05),
    secondary = Color(0xFF38BDF8),
    background = Color(0xFF11151B),
    surface = Color(0xFF161B22),
    surfaceVariant = Color(0xFF1E252E),
    surfaceContainer = Color(0xFF1A2028),
)

@Composable
fun DKTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = DkColors, content = content)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(vm: AppViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) {
        vm.message?.let { snack.showSnackbar(it); vm.message = null }
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importUri(it) }
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { vm.saveTo(it) }
    }
    val onSaveLocal = { saveLauncher.launch(vm.suggestedFileName()) }
    // jump to preview when a slice finishes
    LaunchedEffect(vm.result) { if (vm.result != null) tab = 2 }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("DK Slicer", fontWeight = FontWeight.Bold) },
                actions = {
                    TextButton(onClick = { openLauncher.launch(arrayOf("*/*")) }) { Text("파일 열기") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Filled.Home, null) }, label = { Text("플레이트") })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Filled.Settings, null) }, label = { Text("설정") })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Filled.PlayArrow, null) }, label = { Text("미리보기·출력") })
            }
        },
        snackbarHost = { SnackbarHost(snack) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> PlateTab(vm, onOpen = { openLauncher.launch(arrayOf("*/*")) })
                1 -> SettingsTab(vm)
                else -> PreviewTab(vm, onSave = { saveLauncher.launch(vm.suggestedFileName()) })
            }
        }
    }

    vm.sliceProgress?.let { p ->
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            dismissButton = { TextButton(onClick = { vm.cancelSlice() }) { Text("취소") } },
            title = { Text("슬라이스 중… ${(p * 100).roundToInt()}%") },
            text = { LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) },
        )
    }
    vm.uploadIssue?.let { issue ->
        AlertDialog(
            onDismissRequest = { vm.dismissUploadIssue() },
            title = {
                Text(if (issue.notOnCard) "업로드는 끝났지만 SD카드에 파일이 없어요" else "SD카드에 파일이 있는지 확인하지 못했어요")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (issue.notOnCard) {
                        Text("전송은 100%까지 갔지만 보드의 SD카드 목록에서 ${issue.sdPath} 파일을 제대로 찾지 못했어요. MKS TinyBee에서 가끔 생기는 문제예요.")
                    } else {
                        Text("업로드는 끝났지만 보드에서 SD카드 파일 목록을 받지 못해서, 파일이 제대로 저장됐는지 확인할 수 없어요.")
                    }
                    Text(issue.detail, fontSize = 12.sp, color = Color(0xFFA0AEC0))
                    Text(
                        if (issue.wantedPrint) "그래서 출력은 자동으로 시작하지 않았어요." else "출력은 시작하지 않았어요.",
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!issue.notOnCard) Text("프린터 화면의 SD카드 메뉴에서 파일을 확인한 뒤 출력을 시작해도 돼요.", fontSize = 12.sp)
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { vm.retryUpload() }) { Text("다시 업로드") }
                    TextButton(onClick = { vm.dismissUploadIssue(); onSaveLocal() }) { Text("휴대폰에 G-code 저장") }
                    if (!issue.notOnCard) TextButton(onClick = { vm.startPrintAnyway() }) { Text("그래도 출력 시작") }
                    TextButton(onClick = { vm.dismissUploadIssue() }) { Text("닫기") }
                }
            },
        )
    }
    vm.busyText?.let { t ->
        AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text(t) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) })
    }
}

// ====================================================================== plate

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlateTab(vm: AppViewModel, onOpen: () -> Unit) {
    val s = vm.settings
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF0D1116))) {
            Model3DView(vm.objects, vm.selectedId, s.bedX.toFloat(), s.bedY.toFloat(), Modifier.fillMaxSize())
            if (vm.objects.isEmpty()) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("STL 또는 3MF 파일을 불러오세요", color = Color(0xFFA0AEC0))
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onOpen) { Text("파일 열기") }
                }
            } else {
                Text("드래그: 회전 · 핀치: 확대", fontSize = 11.sp, color = Color(0xFF6B7785), modifier = Modifier.align(Alignment.TopStart).padding(8.dp))
            }
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (vm.objects.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(vm.objects, key = { it.id }) { o ->
                        FilterChip(selected = o.id == vm.selectedId, onClick = { vm.selectedId = o.id }, label = { Text(o.name.take(18)) })
                    }
                }
            }
            val sel = vm.selected
            if (sel != null) {
                val b = remember(sel) { sel.orientedMesh().bounds }
                Text("크기 ${fmt1(b.sizeX)} × ${fmt1(b.sizeY)} × ${fmt1(b.sizeZ)} mm  ·  위치 ${fmt1(sel.posX)}, ${fmt1(sel.posY)}", fontSize = 13.sp, color = Color(0xFFA0AEC0))
                // scale
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("배율", Modifier.width(44.dp))
                    Slider(value = sel.scalePercent.toFloat().coerceIn(10f, 400f), onValueChange = { vm.setScale((it / 5).roundToInt() * 5.0) },
                        valueRange = 10f..400f, modifier = Modifier.weight(1f))
                    NumberField(sel.scalePercent, "%", Modifier.width(96.dp)) { vm.setScale(it) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Z 회전", Modifier.width(44.dp), fontSize = 13.sp)
                    Slider(value = sel.rotZDeg.toFloat().coerceIn(0f, 359f), onValueChange = { vm.setRotZ((it / 5).roundToInt() * 5.0 % 360) }, valueRange = 0f..359f, modifier = Modifier.weight(1f))
                    Text("${sel.rotZDeg.roundToInt()}°", Modifier.width(48.dp))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SmallBtn("Z −90°") { vm.rotateZ(-90.0) }
                    SmallBtn("Z +90°") { vm.rotateZ(90.0) }
                    SmallBtn("X 90°") { vm.rotateX90() }
                    SmallBtn("Y 90°") { vm.rotateY90() }
                    SmallBtn("초기화") { vm.resetSelected() }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SmallBtn("◀ 5") { vm.moveSelected(-5.0, 0.0) }
                    SmallBtn("▶ 5") { vm.moveSelected(5.0, 0.0) }
                    SmallBtn("▲ 5") { vm.moveSelected(0.0, 5.0) }
                    SmallBtn("▼ 5") { vm.moveSelected(0.0, -5.0) }
                    SmallBtn("복제") { vm.duplicateSelected() }
                    SmallBtn("삭제") { vm.deleteSelected() }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpen, modifier = Modifier.weight(1f)) { Text("추가") }
                OutlinedButton(onClick = { vm.arrange() }, enabled = vm.objects.isNotEmpty(), modifier = Modifier.weight(1f)) { Text("자동 배치") }
                Button(onClick = { vm.slice() }, enabled = vm.objects.isNotEmpty(), modifier = Modifier.weight(1.3f)) { Text("슬라이스") }
            }
            Text("${s.presetName} · 레이어 ${fmt(s.layerHeight)} mm · 채우기 ${s.infillPercent}% · ${s.nozzleTemp}/${s.bedTemp}°C · 서포트 없음",
                fontSize = 12.sp, color = Color(0xFF6B7785))
        }
    }
}

@Composable
private fun SmallBtn(text: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), modifier = Modifier.height(36.dp)) {
        Text(text, fontSize = 13.sp)
    }
}

private fun fmt1(v: Double) = String.format(java.util.Locale.US, "%.1f", v)

// ====================================================================== number field

@Composable
fun NumberField(value: Double, suffix: String, modifier: Modifier = Modifier, label: String? = null, onCommit: (Double) -> Unit) {
    var text by remember { mutableStateOf(fmt(value)) }
    LaunchedEffect(value) { if (text.replace(',', '.').toDoubleOrNull() != value) text = fmt(value) }
    OutlinedTextField(
        value = text,
        onValueChange = { t ->
            text = t
            t.replace(',', '.').toDoubleOrNull()?.let(onCommit)
        },
        label = label?.let { { Text(it, fontSize = 12.sp) } },
        suffix = { Text(suffix, fontSize = 12.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier,
    )
}

// ====================================================================== settings

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingsTab(vm: AppViewModel) {
    val s = vm.settings
    val up: (SliceSettings) -> Unit = { vm.updateSettings(it) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("프리셋 (Anet A8)", fontWeight = FontWeight.Bold)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SliceSettings.presets.forEachIndexed { i, p ->
                SegmentedButton(selected = s.presetName == p.presetName, onClick = { vm.applyPreset(p) },
                    shape = SegmentedButtonDefaults.itemShape(i, SliceSettings.presets.size)) { Text(p.presetName) }
            }
        }
        Text("프리셋을 누르면 해당 기본값으로 모두 초기화됩니다.", fontSize = 11.sp, color = Color(0xFF6B7785))

        Section("레이어") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("레이어 높이 ${fmt(s.layerHeight)} mm", Modifier.width(150.dp), fontSize = 14.sp)
                Slider(value = s.layerHeight.toFloat(), onValueChange = { up(s.copy(layerHeight = (it * 50).roundToInt() / 50.0)) },
                    valueRange = 0.1f..0.3f, steps = 9, modifier = Modifier.weight(1f))
            }
            Grid {
                NumberField(s.firstLayerHeight, "mm", Modifier.weight(1f), "첫 레이어") { up(s.copy(firstLayerHeight = it)) }
                NumberField(s.extrusionWidth, "mm", Modifier.weight(1f), "압출 폭") { up(s.copy(extrusionWidth = it)) }
            }
        }
        Section("벽 · 채우기") {
            Grid {
                NumberField(s.perimeters.toDouble(), "개", Modifier.weight(1f), "벽 수") { up(s.copy(perimeters = it.toInt())) }
                NumberField(s.topLayers.toDouble(), "층", Modifier.weight(1f), "윗면") { up(s.copy(topLayers = it.toInt())) }
                NumberField(s.bottomLayers.toDouble(), "층", Modifier.weight(1f), "바닥") { up(s.copy(bottomLayers = it.toInt())) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("채우기 ${s.infillPercent}%", Modifier.width(110.dp), fontSize = 14.sp)
                Slider(value = s.infillPercent.toFloat(), onValueChange = { up(s.copy(infillPercent = (it / 5).roundToInt() * 5)) },
                    valueRange = 0f..100f, steps = 19, modifier = Modifier.weight(1f))
            }
            Text("패턴: 직선(±45° 교차) · 서포트: 없음", fontSize = 11.sp, color = Color(0xFF6B7785))
        }
        Section("속도 (mm/s)") {
            Grid {
                NumberField(s.printSpeed, "", Modifier.weight(1f), "출력") { up(s.copy(printSpeed = it)) }
                NumberField(s.perimeterSpeed, "", Modifier.weight(1f), "벽") { up(s.copy(perimeterSpeed = it)) }
            }
            Grid {
                NumberField(s.firstLayerSpeed, "", Modifier.weight(1f), "첫 레이어") { up(s.copy(firstLayerSpeed = it)) }
                NumberField(s.travelSpeed, "", Modifier.weight(1f), "이동") { up(s.copy(travelSpeed = it)) }
            }
        }
        Section("온도 (°C)") {
            Grid {
                NumberField(s.nozzleTemp.toDouble(), "°C", Modifier.weight(1f), "노즐") { up(s.copy(nozzleTemp = it.toInt())) }
                NumberField(s.bedTemp.toDouble(), "°C", Modifier.weight(1f), "베드") { up(s.copy(bedTemp = it.toInt())) }
            }
        }
        Section("리트랙션") {
            Grid {
                NumberField(s.retractLength, "mm", Modifier.weight(1f), "길이") { up(s.copy(retractLength = it)) }
                NumberField(s.retractSpeed, "mm/s", Modifier.weight(1f), "속도") { up(s.copy(retractSpeed = it)) }
                NumberField(s.zHop, "mm", Modifier.weight(1f), "Z-hop") { up(s.copy(zHop = it)) }
            }
        }
        Section("스커트 · 냉각") {
            Grid {
                NumberField(s.skirtLoops.toDouble(), "바퀴", Modifier.weight(1f), "스커트") { up(s.copy(skirtLoops = it.toInt())) }
                NumberField(s.skirtDistance, "mm", Modifier.weight(1f), "거리") { up(s.copy(skirtDistance = it)) }
            }
            Grid {
                NumberField(s.fanPercent.toDouble(), "%", Modifier.weight(1f), "팬") { up(s.copy(fanPercent = it.toInt())) }
                NumberField(s.fanFromLayer.toDouble(), "층부터", Modifier.weight(1f), "팬 시작") { up(s.copy(fanFromLayer = it.toInt())) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("시작 전 퍼지 라인", Modifier.weight(1f))
                Switch(checked = s.purgeLine, onCheckedChange = { up(s.copy(purgeLine = it)) })
            }
            Grid {
                NumberField(s.extrusionMultiplier * 100, "%", Modifier.weight(1f), "압출 배율") { up(s.copy(extrusionMultiplier = it / 100.0)) }
                NumberField(s.filamentDensity, "g/cm³", Modifier.weight(1f), "필라멘트 밀도") { up(s.copy(filamentDensity = it)) }
            }
        }
        Section("프린터 (MKS TinyBee · ESP3D)") {
            val pr = vm.printerPrefs
            var ip by remember { mutableStateOf(pr.ip) }
            OutlinedTextField(ip, { ip = it.trim(); vm.updatePrinter(pr.copy(ip = ip)) }, label = { Text("프린터 IP") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
            Text("업로드 경로", fontSize = 13.sp)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(Esp3d.UPLOAD_V1 to "/upload (ESP3DLib 1.x)", Esp3d.UPLOAD_V3 to "/sdfiles (ESP3D 3.x)").forEachIndexed { i, (path, label) ->
                    SegmentedButton(selected = pr.uploadPath == path, onClick = { vm.updatePrinter(pr.copy(uploadPath = path)) },
                        shape = SegmentedButtonDefaults.itemShape(i, 2)) { Text(label, fontSize = 11.sp) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = pr.printAfterUpload, onCheckedChange = { vm.updatePrinter(pr.copy(printAfterUpload = it)) })
                Text("업로드 후 바로 출력")
            }
            OutlinedButton(onClick = { vm.testConnection() }) { Text("연결 테스트") }
            Text("휴대폰을 보드 Wi-Fi(기본 MARLIN_ESP, 192.168.0.1)에 연결하세요. '인터넷 없음' 경고가 떠도 연결 유지를 선택하세요.",
                fontSize = 11.sp, color = Color(0xFF6B7785))
        }
        Text("DK Slicer ${com.dk.slicer.BuildConfig.VERSION_NAME} · 오프라인 슬라이서", fontSize = 11.sp, color = Color(0xFF6B7785))
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = Accent)
            content()
        }
    }
}

@Composable
private fun Grid(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

// ====================================================================== preview / output

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreviewTab(vm: AppViewModel, onSave: () -> Unit) {
    val r = vm.result
    if (r == null) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("아직 슬라이스 결과가 없습니다", color = Color(0xFFA0AEC0))
            Spacer(Modifier.height(12.dp))
            Button(onClick = { vm.slice() }, enabled = vm.objects.isNotEmpty()) { Text("슬라이스") }
        }
        return
    }
    val n = r.previews.size
    var layer by remember(r) { mutableIntStateOf(0) }
    var showTravel by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF0D1116))) {
            LayerPreviewView(r.previews, layer, showTravel, r.settings.extrusionWidth.toFloat(), r.settings.bedX.toFloat(), r.settings.bedY.toFloat(), Modifier.fillMaxSize())
            Text("레이어 ${layer + 1}/$n · Z ${fmt(r.previews.getOrNull(layer)?.z ?: 0.0)} mm", modifier = Modifier.align(Alignment.TopStart).padding(8.dp), fontSize = 13.sp)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { if (layer > 0) layer-- }) { Text("−") }
                Slider(value = layer.toFloat(), onValueChange = { layer = it.roundToInt().coerceIn(0, n - 1) }, valueRange = 0f..(n - 1).coerceAtLeast(1).toFloat(), modifier = Modifier.weight(1f))
                TextButton(onClick = { if (layer < n - 1) layer++ }) { Text("+") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PathLabels.forEach { (t, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(PathColors[t]!!, RoundedCornerShape(2.dp)))
                        Spacer(Modifier.width(4.dp)); Text(label, fontSize = 12.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = showTravel, onCheckedChange = { showTravel = it }, modifier = Modifier.size(28.dp))
                    Text("이동 표시", fontSize = 12.sp)
                }
            }
            val st = r.stats
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("예상 시간 ${formatTime(st.timeSec)}", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("필라멘트 ${String.format(java.util.Locale.US, "%.2f", st.filamentMm / 1000)} m · ${String.format(java.util.Locale.US, "%.1f", st.filamentGrams)} g · ${st.layerCount} 레이어")
                    Text("범위 X ${fmt1(st.minX)}–${fmt1(st.maxX)} · Y ${fmt1(st.minY)}–${fmt1(st.maxY)} · Z ${fmt1(st.maxZ)} mm",
                        fontSize = 12.sp, color = if (st.insideBed(r.settings)) Color(0xFFA0AEC0) else Color(0xFFE5484D))
                    Text("가열 시간 제외 · 대략적인 추정치", fontSize = 11.sp, color = Color(0xFF6B7785))
                }
            }
            Button(onClick = onSave, modifier = Modifier.fillMaxWidth()) { Text("G-code 저장 (SD 카드 / 파일)") }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("프린터로 전송 · ${vm.printerPrefs.ip}", fontWeight = FontWeight.SemiBold, color = Accent)
                    OutlinedTextField(vm.uploadName, { vm.uploadName = it }, label = { Text("SD 파일 이름 (8.3 형식으로 변환)") }, singleLine = true,
                        supportingText = { Text("→ ${Esp3d.dosName(vm.uploadName.ifBlank { r.name })}") }, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = vm.printerPrefs.printAfterUpload, onCheckedChange = { vm.updatePrinter(vm.printerPrefs.copy(printAfterUpload = it)) })
                        Text("업로드 후 바로 출력")
                    }
                    val up = vm.uploadProgress
                    if (up != null) {
                        LinearProgressIndicator(progress = { up }, modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("업로드 중… ${(up * 100).roundToInt()}%", Modifier.weight(1f))
                            TextButton(onClick = { vm.cancelUpload() }) { Text("취소") }
                        }
                    } else {
                        Button(onClick = { vm.sendToPrinter() }, modifier = Modifier.fillMaxWidth()) { Text("프린터로 전송") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SmallBtn("일시정지 M25") { vm.sendCommand("M25") }
                        SmallBtn("재개 M24") { vm.sendCommand("M24") }
                        SmallBtn("연결 테스트") { vm.testConnection() }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun formatTime(sec: Double): String {
    val m = (sec / 60).roundToInt()
    return if (m >= 60) "${m / 60}시간 ${m % 60}분" else "${m}분"
}
