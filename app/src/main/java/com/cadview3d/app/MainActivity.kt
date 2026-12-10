package com.cadview3d.app

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val nativeVersion = runCatching { NativeCoreBridge().version() }.getOrDefault("Native core unavailable")
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { CADViewHome(nativeVersion, contentResolver, cacheDir) } }
    }
}

private data class PickedFile(val name: String, val mime: String)

private data class AssemblyTreeRow(val key: String, val node: AssemblyNode, val depth: Int)

private fun describeFile(resolver: ContentResolver, uri: Uri): PickedFile {
    val name = resolver.query(uri, null, null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
    } ?: uri.lastPathSegment ?: "unknown"
    return PickedFile(name, resolver.getType(uri) ?: "unknown")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CADViewHome(nativeVersion: String, resolver: ContentResolver, cacheDir: File) {
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var selectedFile by remember { mutableStateOf<PickedFile?>(null) }
    var mesh by remember { mutableStateOf<MeshData?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var modelViewer by remember(mesh) { mutableStateOf<StlSurfaceView?>(null) }
    var componentSheetOpen by remember(mesh) { mutableStateOf(false) }
    var componentSearch by remember(mesh) { mutableStateOf("") }
    val expandedAssemblyNodes = remember(mesh) { mutableStateMapOf<String, Boolean>() }
    var selectedComponent by remember(mesh) { mutableIntStateOf(-1) }
    var fileInfoOpen by remember { mutableStateOf(false) }
    var viewMenuExpanded by remember { mutableStateOf(false) }
    var appearanceMenuExpanded by remember { mutableStateOf(false) }
    var viewerBackground by remember { mutableIntStateOf(0xFF131117.toInt()) }
    var colorPalette by remember(mesh) { mutableIntStateOf(1) }
    var explodePanelOpen by remember { mutableStateOf(false) }
    var explodeFactor by remember(mesh) { mutableFloatStateOf(0f) }
    var measurementMode by remember(mesh) { mutableStateOf(false) }
    var pendingMeasurePoint by remember(mesh) { mutableStateOf<FloatArray?>(null) }
    var measurements by remember(mesh) { mutableStateOf<List<List<FloatArray>>>(emptyList()) }
    var sectionEnabled by remember(mesh) { mutableStateOf(false) }
    var sectionAxis by remember(mesh) { mutableIntStateOf(0) }
    var sectionPosition by remember(mesh) { mutableFloatStateOf(0f) }
    var sectionDragMode by remember(mesh) { mutableStateOf(false) }
    val componentVisibility = remember(mesh) {
        mutableStateListOf<Boolean>().apply { repeat(mesh?.components?.size ?: 0) { add(true) } }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedUri = uri
            selectedFile = runCatching { describeFile(resolver, uri) }.getOrNull()
            mesh = null
            loadError = null
        }
    }

    LaunchedEffect(selectedUri) {
        val uri = selectedUri ?: return@LaunchedEffect
        val file = selectedFile ?: return@LaunchedEffect
        val extension = file.name.substringAfterLast('.', "").lowercase()
        if (extension !in setOf("stl", "step", "stp")) return@LaunchedEffect
        loading = true
        loadError = null
        try {
            mesh = withContext(Dispatchers.IO) {
                when (extension) {
                    "stl" -> resolver.openInputStream(uri)?.use { StlLoader.load(it) }
                        ?: throw IllegalStateException("Не удалось открыть STL")
                    "step", "stp" -> {
                        val temp = File.createTempFile("cadview-import-", ".$extension", cacheDir)
                        try {
                            resolver.openInputStream(uri)?.use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
                                ?: throw IllegalStateException("Не удалось открыть STEP")
                            val components = NativeCoreBridge().loadStepXcafComponents(temp.absolutePath)
                            if (components.isEmpty()) throw IllegalArgumentException("OCCT XCAF не смог прочитать STEP или в нём нет геометрии")
                            StlLoader.fromRawComponents(
                                rawComponents = components.map { it.positions }.toTypedArray(),
                                names = components.map { it.name },
                                colors = components.map { it.color }.toTypedArray()
                            )
                        } finally { temp.delete() }
                    }
                    else -> null
                }
            }
        } catch (e: Exception) {
            loadError = e.message ?: "Ошибка чтения 3D-файла"
        } finally { loading = false }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
            // Compact file toolbar: file details are available on demand.
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    selectedFile?.name ?: "CADView 3D",
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Box {
                    IconTextButton("📂", "Открыть файл") { picker.launch(arrayOf("*/*")) }
                }
                Spacer(Modifier.width(4.dp))
                Box {
                    IconTextButton("◐", "Цвет деталей и фон") { appearanceMenuExpanded = true }
                    DropdownMenu(
                        expanded = appearanceMenuExpanded,
                        onDismissRequest = { appearanceMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Цвет деталей") },
                            onClick = { appearanceMenuExpanded = false },
                            enabled = false
                        )
                        listOf("Контраст", "Холодная", "Тёплая").forEachIndexed { index, label ->
                            DropdownMenuItem(
                                text = { Text((if (colorPalette == index) "✓  " else "     ") + label) },
                                onClick = {
                                    colorPalette = index
                                    modelViewer?.setColorPalette(index)
                                    appearanceMenuExpanded = false
                                }
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Цвет фона") }, onClick = { appearanceMenuExpanded = false }, enabled = false)
                        listOf(
                            "Тёмный" to 0xFF131117.toInt(),
                            "Чёрно-синий" to 0xFF080B12.toInt(),
                            "Светлый" to 0xFFD9DEE8.toInt(),
                            "Серый" to 0xFF808A9A.toInt()
                        ).forEach { (label, color) ->
                            DropdownMenuItem(
                                text = { Text((if (viewerBackground == color) "✓  " else "     ") + label) },
                                onClick = {
                                    viewerBackground = color
                                    modelViewer?.setSceneBackgroundColor(color)
                                    appearanceMenuExpanded = false
                                }
                            )
                        }
                    }
                }
                Spacer(Modifier.width(4.dp))
                IconTextButton("ⓘ", "Информация о файле") { fileInfoOpen = true }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (mesh != null) {
                    AndroidView(
                        factory = { context ->
                            StlSurfaceView(context, mesh!!).also { view ->
                                modelViewer = view
                                view.setSceneBackgroundColor(viewerBackground)
                                view.onComponentPicked = { index ->
                                    selectedComponent = index
                                    modelViewer?.selectComponent(index)
                                }
                                view.onMeasurementPointPicked = { point ->
                                    val first = pendingMeasurePoint
                                    if (first == null) pendingMeasurePoint = point
                                    else {
                                        measurements = measurements + listOf(listOf(first, point))
                                        pendingMeasurePoint = null
                                    }
                                }
                            }
                        },
                        update = { view ->
                            modelViewer = view
                            view.setSceneBackgroundColor(viewerBackground)
                            view.setColorPalette(colorPalette)
                            view.setExplodeFactor(explodeFactor)
                            view.setMeasurementMode(measurementMode)
                            view.setMeasurements(measurements.flatMap { it } + listOfNotNull(pendingMeasurePoint))
                            view.setSectionPlane(sectionAxis, sectionPosition, sectionEnabled)
                            view.setSectionDragMode(sectionDragMode)
                            view.selectComponent(selectedComponent)
                            componentVisibility.forEachIndexed { index, visible -> view.setComponentVisible(index, visible) }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    // CAD-style XYZ orientation gizmo. Center opens extra view commands.
                    Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                        AxisNavigationGizmo(
                            onDirection = { direction -> modelViewer?.setAxisView(direction) },
                            onCenter = { viewMenuExpanded = true }
                        )
                        DropdownMenu(
                            expanded = viewMenuExpanded,
                            onDismissRequest = { viewMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Изометрия") },
                                onClick = { modelViewer?.setView(ModelView.ISOMETRIC); viewMenuExpanded = false }
                            )
                            DropdownMenuItem(
                                text = { Text("Сбросить ориентацию") },
                                onClick = { modelViewer?.resetView(); viewMenuExpanded = false }
                            )
                        }
                    }
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            when {
                                loading -> "Загрузка и построение 3D-сетки…"
                                loadError != null -> loadError!!
                                else -> "3D-модель появится здесь"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (sectionEnabled && mesh != null) {
                Card(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Сечение модели", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            TextButton(onClick = { sectionEnabled = false; sectionDragMode = false; modelViewer?.setSectionDragMode(false); modelViewer?.setSectionPlane(sectionAxis, sectionPosition, false) }) { Text("Готово") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            listOf("X", "Y", "Z").forEachIndexed { index, axis ->
                                if (sectionAxis == index) Button(onClick = { sectionAxis = index; modelViewer?.setSectionPlane(index, sectionPosition, true) }, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp)) { Text(axis) }
                                else OutlinedButton(onClick = { sectionAxis = index; modelViewer?.setSectionPlane(index, sectionPosition, true) }, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp)) { Text(axis) }
                            }
                            Spacer(Modifier.weight(1f))
                            Text("${(sectionPosition * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                        }
                        Slider(value = sectionPosition, onValueChange = {
                            sectionPosition = it
                            modelViewer?.setSectionPlane(sectionAxis, it, true)
                        }, valueRange = -1.2f..1.2f)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Перетаскивать плоскость пальцем", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Switch(checked = sectionDragMode, onCheckedChange = {
                                sectionDragMode = it
                                modelViewer?.setSectionDragMode(it)
                            })
                        }
                        Text("Когда режим включён, горизонтальный свайп по модели двигает плоскость вместо вращения.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (measurementMode && mesh != null) {
                Card(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Измерения", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            TextButton(onClick = {
                                measurements = emptyList(); pendingMeasurePoint = null
                                modelViewer?.setMeasurements(emptyList())
                            }) { Text("Очистить") }
                            TextButton(onClick = { measurementMode = false; pendingMeasurePoint = null }) { Text("Готово") }
                        }
                        Text(if (pendingMeasurePoint == null) "Коснитесь первой точки, затем второй. Есть привязка к ближайшим вершинам сетки." else "Первая точка отмечена красным — укажите вторую точку.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        measurements.forEachIndexed { index, pair ->
                            val a = pair[0]; val b = pair[1]
                            val dx = b[0] - a[0]; val dy = b[1] - a[1]; val dz = b[2] - a[2]
                            val distance = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
                            Text("${index + 1}. ${String.format(java.util.Locale.getDefault(), "%.2f мм", distance)}",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            if (explodePanelOpen && mesh != null && mesh!!.components.size > 1) {
                Card(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Разнесение деталей", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            Text("${(explodeFactor * 100).toInt()}%", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary)
                            TextButton(onClick = { explodeFactor = 0f; modelViewer?.setExplodeFactor(0f) }) { Text("Сброс") }
                        }
                        Slider(value = explodeFactor, onValueChange = {
                            explodeFactor = it
                            modelViewer?.setExplodeFactor(it)
                        }, valueRange = 0f..1f)
                    }
                }
            }

            // Minimal bottom toolbar; the component tree opens the existing bottom sheet.
            Row(
                Modifier.fillMaxWidth().height(48.dp).padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconTextButton(
                    "⇱",
                    "Взрыв-схема",
                    enabled = (mesh?.components?.size ?: 0) > 1,
                    modifier = Modifier.weight(1f)
                ) { explodePanelOpen = !explodePanelOpen }
                IconTextButton(
                    "◩",
                    "Сечение модели",
                    enabled = mesh != null,
                    modifier = Modifier.weight(1f)
                ) {
                    sectionEnabled = !sectionEnabled
                    modelViewer?.setSectionPlane(sectionAxis, sectionPosition, sectionEnabled)
                }
                IconTextButton(
                    "↔",
                    "Измерить расстояние",
                    enabled = mesh != null,
                    modifier = Modifier.weight(1f)
                ) {
                    measurementMode = !measurementMode
                    pendingMeasurePoint = null
                    modelViewer?.setMeasurementMode(measurementMode)
                }
                IconTextButton(
                    "☷",
                    "Дерево объектов",
                    enabled = (mesh?.components?.size ?: 0) > 1,
                    modifier = Modifier.weight(1f)
                ) { componentSheetOpen = true }
                OutlinedButton(
                    onClick = { modelViewer?.resetView() },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    modifier = Modifier.height(40.dp)
                ) { Text("Вписать") }
            }
        }
    }

    if (fileInfoOpen) {
        val file = selectedFile
        AlertDialog(
            onDismissRequest = { fileInfoOpen = false },
            title = { Text("Информация о файле") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(file?.name ?: "Файл не выбран")
                    if (file != null) Text("Формат: ${FormatRegistry.labelFor(file.name)}")
                    if (loading) Text("Состояние: загрузка модели…")
                    else if (loadError != null) Text("Ошибка: $loadError", color = MaterialTheme.colorScheme.error)
                    else if (mesh != null) {
                        Text("Треугольников: ${mesh!!.triangleCount}")
                        Text("Компонентов: ${mesh!!.components.size}")
                    } else if (file != null) Text("Тип: ${file.mime}")
                }
            },
            confirmButton = { TextButton(onClick = { fileInfoOpen = false }) { Text("Закрыть") } }
        )
    }

    if (componentSheetOpen && mesh != null && mesh!!.components.size > 1) {
        ModalBottomSheet(onDismissRequest = { componentSheetOpen = false }, sheetState = sheetState) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.82f).padding(horizontal = 16.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Дерево объектов", style = MaterialTheme.typography.titleLarge)
                        Text("${mesh!!.components.size} деталей", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { componentSheetOpen = false }) { Text("Готово") }
                }
                OutlinedTextField(
                    value = componentSearch,
                    onValueChange = { componentSearch = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Поиск детали") }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { componentVisibility.indices.forEach { componentVisibility[it] = true } }) {
                        Text("Показать все")
                    }
                    TextButton(onClick = { componentVisibility.indices.forEach { componentVisibility[it] = false } }) {
                        Text("Скрыть все")
                    }
                }
                val query = componentSearch.trim()
                val matchingCount = mesh!!.components.count { it.name.contains(query, ignoreCase = true) }
                Text("Найдено деталей: $matchingCount", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)

                val treeRows = mutableListOf<AssemblyTreeRow>()
                fun hasMatch(node: AssemblyNode): Boolean {
                    val ownMatch = node.componentIndex?.let { mesh!!.components[it].name.contains(query, ignoreCase = true) } == true
                    return ownMatch || node.name.contains(query, ignoreCase = true) ||
                        node.children.any { hasMatch(it) }
                }
                fun appendTree(nodes: List<AssemblyNode>, parentKey: String, depth: Int) {
                    nodes.forEachIndexed { index, node ->
                        val key = if (parentKey.isEmpty()) "$index:${node.name}" else "$parentKey/$index:${node.name}"
                        if (query.isNotEmpty() && !hasMatch(node)) return@forEachIndexed
                        treeRows.add(AssemblyTreeRow(key, node, depth))
                        if (node.children.isNotEmpty()) {
                            val expanded = if (query.isNotEmpty()) true else expandedAssemblyNodes[key] ?: true
                            if (expanded) appendTree(node.children, key, depth + 1)
                        }
                    }
                }
                if (mesh!!.assemblyTree.isNotEmpty()) {
                    appendTree(mesh!!.assemblyTree, "", 0)
                } else {
                    mesh!!.components.forEachIndexed { index, component ->
                        if (component.name.contains(query, ignoreCase = true)) {
                            treeRows.add(AssemblyTreeRow("component-$index", AssemblyNode(component.name, index), 0))
                        }
                    }
                }

                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    itemsIndexed(treeRows, key = { _, row -> row.key }) { _, treeRow ->
                        val node = treeRow.node
                        val componentIndex = node.componentIndex
                        val component = componentIndex?.let { mesh!!.components[it] }
                        val isGroup = node.children.isNotEmpty()
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    if (isGroup) {
                                        expandedAssemblyNodes[treeRow.key] = !(expandedAssemblyNodes[treeRow.key] ?: true)
                                    } else if (componentIndex != null) {
                                        selectedComponent = if (selectedComponent == componentIndex) -1 else componentIndex
                                        modelViewer?.selectComponent(selectedComponent)
                                    }
                                }
                                .padding(start = (treeRow.depth * 16).dp, top = 3.dp, bottom = 3.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isGroup) {
                                Text(if ((expandedAssemblyNodes[treeRow.key] ?: true) || query.isNotEmpty()) "▾" else "▸",
                                    modifier = Modifier.width(24.dp), color = MaterialTheme.colorScheme.primary)
                                Text(node.name, modifier = Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.titleSmall)
                                Text("${node.children.size}", style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else if (component != null && componentIndex != null) {
                                Checkbox(
                                    checked = componentVisibility.getOrElse(componentIndex) { true },
                                    onCheckedChange = { checked ->
                                        componentVisibility[componentIndex] = checked
                                        modelViewer?.setComponentVisible(componentIndex, checked)
                                    }
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(component.name.substringAfterLast(" / "), color = if (selectedComponent == componentIndex)
                                        MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                                    Text("${component.positions.size / 9} треугольников",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (selectedComponent == componentIndex) Text("Выбрана",
                                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun AxisNavigationGizmo(onDirection: (Int) -> Unit, onCenter: () -> Unit) {
    val axisX = androidx.compose.ui.graphics.Color(0xFFFF626B)
    val axisY = androidx.compose.ui.graphics.Color(0xFF59C78D)
    val axisZ = androidx.compose.ui.graphics.Color(0xFF579BFF)
    androidx.compose.foundation.Canvas(
        modifier = Modifier.size(124.dp).pointerInput(Unit) {
            detectTapGestures { tap ->
                val cx = size.width * 0.43f
                val cy = size.height * 0.55f
                val s = density
                val targets = listOf(
                    0 to androidx.compose.ui.geometry.Offset(cx + 42f * s, cy),
                    1 to androidx.compose.ui.geometry.Offset(cx - 42f * s, cy),
                    2 to androidx.compose.ui.geometry.Offset(cx, cy + 42f * s),
                    3 to androidx.compose.ui.geometry.Offset(cx, cy - 42f * s),
                    4 to androidx.compose.ui.geometry.Offset(cx - 30f * s, cy - 30f * s),
                    5 to androidx.compose.ui.geometry.Offset(cx + 30f * s, cy + 30f * s)
                )
                val nearest = targets.minByOrNull { (_, p) ->
                    val dx = tap.x - p.x; val dy = tap.y - p.y
                    dx * dx + dy * dy
                }
                if (nearest != null) {
                    val dx = tap.x - nearest.second.x; val dy = tap.y - nearest.second.y
                    if (dx * dx + dy * dy <= 28f * s * 28f * s) onDirection(nearest.first)
                    else {
                        val dx0 = tap.x - cx; val dy0 = tap.y - cy
                        if (dx0 * dx0 + dy0 * dy0 <= 18f * s * 18f * s) onCenter()
                    }
                }
            }
        }
    ) {
        val cx = size.width * 0.43f
        val cy = size.height * 0.55f
        val s = density
        val center = androidx.compose.ui.geometry.Offset(cx, cy)
        val x = androidx.compose.ui.geometry.Offset(cx + 42f * s, cy)
        val nx = androidx.compose.ui.geometry.Offset(cx - 42f * s, cy)
        val y = androidx.compose.ui.geometry.Offset(cx, cy + 42f * s)
        val ny = androidx.compose.ui.geometry.Offset(cx, cy - 42f * s)
        val z = androidx.compose.ui.geometry.Offset(cx - 30f * s, cy - 30f * s)
        val nz = androidx.compose.ui.geometry.Offset(cx + 30f * s, cy + 30f * s)
        drawLine(axisX, center, x, strokeWidth = 5f * s)
        drawLine(axisY, center, y, strokeWidth = 5f * s)
        drawLine(axisZ, center, z, strokeWidth = 5f * s)
        fun marker(p: androidx.compose.ui.geometry.Offset, color: androidx.compose.ui.graphics.Color, label: String? = null, filled: Boolean = true) {
            drawCircle(color, 17f * s, p,
                style = if (filled) androidx.compose.ui.graphics.drawscope.Fill else androidx.compose.ui.graphics.drawscope.Stroke(4f * s))
            if (label != null) {
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = android.graphics.Color.WHITE
                    textSize = 18f * s
                    textAlign = android.graphics.Paint.Align.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                    setShadowLayer(2f * s, 0f, s, android.graphics.Color.DKGRAY)
                }
                drawContext.canvas.nativeCanvas.drawText(label, p.x, p.y + 6f * s, paint)
            }
        }
        marker(x, axisX, "X")
        marker(nx, axisX, filled = false)
        marker(y, axisY, "Y")
        marker(ny, axisY, filled = false)
        marker(z, axisZ, "Z")
        marker(nz, axisZ, filled = false)
        drawCircle(androidx.compose.ui.graphics.Color(0xFFE8EDF5), 8f * s, center)
        drawCircle(androidx.compose.ui.graphics.Color(0xFF273342), 5f * s, center)
    }
}

@Composable
private fun IconTextButton(
    symbol: String,
    description: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(40.dp),
        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 4.dp)
    ) {
        Text(symbol, fontSize = 19.sp)
    }
}
