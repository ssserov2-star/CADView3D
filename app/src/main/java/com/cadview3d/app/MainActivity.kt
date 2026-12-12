package com.cadview3d.app

import android.content.ContentResolver
import android.content.res.Configuration
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private var activeViewer: StlSurfaceView? = null

    override fun onPause() {
        activeViewer?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        activeViewer?.onResume()
        activeViewer?.requestInitialFrames()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val nativeVersion = runCatching { NativeCoreBridge().version() }.getOrDefault("Native core unavailable")
        val uiPreferences = getSharedPreferences("cadview3d_ui", MODE_PRIVATE)
        setContent {
            var darkTheme by remember { mutableStateOf(uiPreferences.getBoolean("dark_theme", true)) }
            val colors = if (darkTheme) darkColorScheme(
                primary = Color(0xFF80B5FF), secondary = Color(0xFF9AAFC6),
                background = Color(0xFF10131B), surface = Color(0xFF1B202B)
            ) else lightColorScheme(
                primary = Color(0xFF245DA8), secondary = Color(0xFF526B83),
                background = Color(0xFFF3F5FA), surface = Color.White
            )
            MaterialTheme(colorScheme = colors, shapes = Shapes(extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(4.dp), small = androidx.compose.foundation.shape.RoundedCornerShape(6.dp), medium = androidx.compose.foundation.shape.RoundedCornerShape(8.dp), large = androidx.compose.foundation.shape.RoundedCornerShape(10.dp))) {
                CADViewHome(nativeVersion, contentResolver, cacheDir, uiPreferences, darkTheme,
                    onViewerChanged = { viewer, attached ->
                        if (attached) activeViewer = viewer
                        else if (activeViewer === viewer) activeViewer = null
                    }) { enabled ->
                    darkTheme = enabled
                    uiPreferences.edit().putBoolean("dark_theme", enabled).apply()
                }
            }
        }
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
private fun CADViewHome(nativeVersion: String, resolver: ContentResolver, cacheDir: File, uiPreferences: SharedPreferences, darkTheme: Boolean, onViewerChanged: (StlSurfaceView, Boolean) -> Unit, onThemeChanged: (Boolean) -> Unit) {
    var selectedUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var selectedFile by remember { mutableStateOf(selectedUri?.let { runCatching { describeFile(resolver, it) }.getOrNull() }) }
    var loadRevision by remember { mutableIntStateOf(0) }
    var mesh by remember { mutableStateOf<MeshData?>(null) }
    val sessionOwner = remember { java.util.concurrent.atomic.AtomicLong(0L) }
    fun releaseSession(id: Long) {
        if (id != 0L) NativeCoreBridge().releaseStepModel(id)
    }
    DisposableEffect(sessionOwner) {
        onDispose { releaseSession(sessionOwner.getAndSet(0L)) }
    }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var modelViewer by remember { mutableStateOf<StlSurfaceView?>(null) }
    var surfaceFrameEpoch by remember(mesh) { mutableIntStateOf(0) }
    var sectionSource by remember(mesh) { mutableStateOf("") }
    var componentSheetOpen by remember(mesh) { mutableStateOf(false) }
    var componentSearch by remember(mesh) { mutableStateOf("") }
    val expandedAssemblyNodes = remember(mesh) { mutableStateMapOf<String, Boolean>() }
    var selectedComponent by remember(mesh) { mutableIntStateOf(-1) }
    var gizmoAngleX by remember(mesh) { mutableFloatStateOf(-20f) }
    var gizmoAngleY by remember(mesh) { mutableFloatStateOf(25f) }
    var fileInfoOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var viewerBackground by remember { mutableIntStateOf(uiPreferences.getInt("background_color", 0xFFF3F5FA.toInt())) }
    var backgroundRed by remember { mutableFloatStateOf(android.graphics.Color.red(viewerBackground).toFloat()) }
    var backgroundGreen by remember { mutableFloatStateOf(android.graphics.Color.green(viewerBackground).toFloat()) }
    var backgroundBlue by remember { mutableFloatStateOf(android.graphics.Color.blue(viewerBackground).toFloat()) }
    var colorPalette by remember(mesh) { mutableIntStateOf(uiPreferences.getInt("model_palette", 1)) }
    var monochromeColor by remember { mutableIntStateOf(uiPreferences.getInt("mono_color", 0xFF4388F5.toInt())) }
    fun applyViewerBackground(color: Int) {
        viewerBackground = color
        backgroundRed = android.graphics.Color.red(color).toFloat()
        backgroundGreen = android.graphics.Color.green(color).toFloat()
        backgroundBlue = android.graphics.Color.blue(color).toFloat()
        uiPreferences.edit().putInt("background_color", color).apply()
        modelViewer?.setSceneBackgroundColor(color)
    }
    var explodePanelOpen by remember(mesh) { mutableStateOf(false) }
    var explodeFactor by remember(mesh) { mutableFloatStateOf(0f) }
    var explodeAxis by remember(mesh) { mutableIntStateOf(0) } // 0 radial; 1..3 X/Y/Z
    var explodeTarget by remember(mesh) { mutableIntStateOf(-1) } // -1 assembly; else stable picked index
    var manualExplode by remember(mesh) { mutableStateOf(false) }
    var manualAxis by remember(mesh) { mutableIntStateOf(0) }
    val manualOffsets = remember(mesh) { mutableStateMapOf<Int, List<Float>>() }
    var explodeAnimationTarget by remember(mesh) { mutableStateOf<Float?>(null) }
    var closeAfterExplode by remember(mesh) { mutableStateOf(false) }
    LaunchedEffect(mesh, explodeAnimationTarget) {
        val target = explodeAnimationTarget ?: return@LaunchedEffect
        val initial = explodeFactor
        val start = withFrameNanos { it }
        while (true) {
            val t = ((withFrameNanos { it } - start) / 650_000_000f).coerceIn(0f, 1f)
            val eased = t*t*(3f-2f*t)
            explodeFactor = initial + (target-initial)*eased
            if (t >= 1f) break
        }
        explodeFactor = target
        explodeAnimationTarget = null
        if (closeAfterExplode) {
            explodePanelOpen = false
            closeAfterExplode = false
        }
    }
    var measurementMode by remember(mesh) { mutableStateOf(false) }
    var pendingMeasurePoint by remember(mesh) { mutableStateOf<FloatArray?>(null) }
    var measurements by remember(mesh) { mutableStateOf<List<List<FloatArray>>>(emptyList()) }
    var showMeasurementBounds by remember(mesh) { mutableStateOf(false) }
    var technicalMeasurementsOpen by remember(mesh) { mutableStateOf(false) }
    var technicalPicking by remember(mesh) { mutableStateOf(false) }
    var technicalRequest by remember(mesh) { mutableStateOf<TechnicalPick?>(null) }
    var technicalFace by remember(mesh) { mutableIntStateOf(0) }
    var technicalBusy by remember(mesh) { mutableStateOf(false) }
    LaunchedEffect(mesh,technicalRequest) {
        val current=mesh ?: return@LaunchedEffect
        val request=technicalRequest ?: return@LaunchedEffect
        technicalBusy=true
        try {
            val id=if(request.upper>request.lower) withContext(Dispatchers.Default) {
                NativeCoreBridge().stepPickCylinder(current.stepSessionId,request.component,
                    request.origin,request.direction,request.lower,request.upper)
            } else 0
            if(technicalRequest===request && measurementMode && technicalPicking) {
                selectedComponent=request.component
                technicalFace=id
                technicalPicking=false
                modelViewer?.setTechnicalPickMode(false)
                technicalMeasurementsOpen=true
            }
        } finally { technicalBusy=false }
    }
    LaunchedEffect(measurementMode) {
        if(!measurementMode) {
            technicalPicking=false
            technicalRequest=null
            modelViewer?.setTechnicalPickMode(false)
        }
    }
    // Scan bounds only when a model is loaded and the user opens measurement tools.
    var measurementBounds by remember(mesh) { mutableStateOf<FloatArray?>(null) }
    var exactMeasurementBounds by remember(mesh) { mutableStateOf<DoubleArray?>(null) }
    var exactBoundsUnavailable by remember(mesh) { mutableStateOf(false) }
    LaunchedEffect(mesh, measurementMode, showMeasurementBounds) {
        val current = mesh
        if (measurementMode && showMeasurementBounds && current != null) {
            if (current.stepSessionId != 0L && exactMeasurementBounds == null && !exactBoundsUnavailable) {
                val bounds = withContext(Dispatchers.Default) { NativeCoreBridge().stepBounds(current.stepSessionId, -1) }
                exactMeasurementBounds = bounds?.takeIf { it.size == 6 && it.all(Double::isFinite) }
                exactBoundsUnavailable = exactMeasurementBounds == null
            }
            if ((current.stepSessionId == 0L || exactBoundsUnavailable) && measurementBounds == null) {
                measurementBounds = withContext(Dispatchers.Default) { measurementExtents(current) }
            }
        }
    }
    var sectionEnabled by remember(mesh) { mutableStateOf(false) }
    var sectionApplied by remember(mesh) { mutableStateOf(false) }
    var sectionAxis by remember(mesh) { mutableIntStateOf(0) }
    var sectionAzimuth by remember(mesh) { mutableFloatStateOf(45f) }
    var sectionElevation by remember(mesh) { mutableFloatStateOf(30f) }
    var sectionAngleOpen by remember(mesh) { mutableStateOf(false) } // compact inline angle editor
    var sectionPosition by remember(mesh) { mutableFloatStateOf(0f) }
    var sectionDragMode by remember(mesh) { mutableStateOf(false) }
    var sectionHelpOpen by remember { mutableStateOf(false) }
    var sectionStyleOpen by remember { mutableStateOf(false) }
    var hatchAutoAngle by remember { mutableStateOf(uiPreferences.getBoolean("hatch_auto_angle", true)) }
    var hatchAngleDegrees by remember { mutableFloatStateOf(uiPreferences.getFloat("hatch_angle_degrees", 45f).coerceIn(0f, 180f)) }
    var hatchPitchScale by remember { mutableFloatStateOf(uiPreferences.getFloat("hatch_pitch_scale", 1f).coerceIn(0.5f, 2f)) }
    var hatchPattern by remember { mutableIntStateOf(uiPreferences.getInt("hatch_pattern", 0).coerceIn(0, 2)) }
    fun saveHatchStyle() {
        uiPreferences.edit().putBoolean("hatch_auto_angle", hatchAutoAngle)
            .putFloat("hatch_angle_degrees", hatchAngleDegrees)
            .putFloat("hatch_pitch_scale", hatchPitchScale)
            .putInt("hatch_pattern", hatchPattern).apply()
    }
    fun invalidateExplodedSection() {
        // Never rebuild expensive caps continuously during slider motion/animation.
        if (sectionEnabled && sectionApplied) {
            sectionApplied = false
            modelViewer?.setSectionPlane(sectionAxis, sectionPosition, true, false, sectionAzimuth, sectionElevation)
        }
    }
    val componentVisibility = remember(mesh) {
        mutableStateListOf<Boolean>().apply { repeat(mesh?.components?.size ?: 0) { add(true) } }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            selectedUri = uri
            selectedFile = runCatching { describeFile(resolver, uri) }.getOrNull()
            loadRevision++
            mesh = null
            releaseSession(sessionOwner.getAndSet(0L))
            loadError = null
        }
    }

    LaunchedEffect(selectedUri, loadRevision) {
        val uri = selectedUri ?: return@LaunchedEffect
        val file = selectedFile ?: return@LaunchedEffect
        val extension = file.name.substringAfterLast('.', "").lowercase()
        if (extension !in setOf("stl", "step", "stp")) return@LaunchedEffect
        loading = true
        loadError = null
        val pendingSession = java.util.concurrent.atomic.AtomicLong(0L)
        try {
            val imported = withContext(Dispatchers.IO) {
                when (extension) {
                    "stl" -> resolver.openInputStream(uri)?.use { StlLoader.load(it) }
                        ?: throw IllegalStateException("Не удалось открыть STL")
                    "step", "stp" -> {
                        val temp = File.createTempFile("cadview-import-", ".$extension", cacheDir)
                        try {
                            resolver.openInputStream(uri)?.use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
                                ?: throw IllegalStateException("Не удалось открыть STEP")
                            val bridge = NativeCoreBridge()
                            // JNI can return null when a reader cannot transfer a file.
                            val nativeModel = bridge.loadStepXcafModel(temp.absolutePath)
                            pendingSession.set(nativeModel?.sessionId ?: 0L)
                            if (nativeModel != null && nativeModel.components.isNotEmpty()) {
                                val components = nativeModel.components
                                StlLoader.fromRawComponents(
                                    rawComponents = components.map { it.positions }.toTypedArray(),
                                    names = components.map { it.name },
                                    colors = components.map { it.color }.toTypedArray(),
                                    componentIds = components.map { it.componentId },
                                    materials = components.map { it.material },
                                    stepSessionId = nativeModel.sessionId
                                )
                            } else {
                                releaseSession(pendingSession.getAndSet(0L))
                                val fallback = bridge.loadStepComponents(temp.absolutePath)
                                if (fallback.isNullOrEmpty()) throw IllegalArgumentException("OCCT не смог прочитать STEP или в нём нет геометрии")
                                StlLoader.fromRawComponents(fallback)
                            }
                        } finally { temp.delete() }
                    }
                    else -> null
                }
            }
            releaseSession(sessionOwner.getAndSet(pendingSession.getAndSet(0L)))
            mesh = imported
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Ошибка чтения 3D-файла"
        } finally {
            releaseSession(pendingSession.getAndSet(0L))
            loading = false
        }
    }

    val configuration = LocalConfiguration.current
    val landscapeTree = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val treeVisible = componentSheetOpen && (mesh?.components?.size ?: 0) > 1
    val treeListState = key(mesh) { rememberLazyListState() }
    BackHandler(enabled = landscapeTree && treeVisible) { componentSheetOpen = false }

    val treeContent: @Composable (Boolean) -> Unit = { compact ->
        Column(Modifier.fillMaxSize().padding(horizontal = if (compact) 6.dp else 8.dp, vertical = 4.dp)) {
            val query = componentSearch.trim()
            val matchingCount = mesh!!.components.count { it.name.contains(query, ignoreCase = true) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicTextField(
                    value = componentSearch,
                    onValueChange = { componentSearch = it },
                    modifier = Modifier.weight(1f).height(36.dp).border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxSize().padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                            if (componentSearch.isEmpty()) Text("Поиск детали", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            inner()
                        }
                    }
                )
                Text("$matchingCount/${mesh!!.components.size}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                CloseIconButton { componentSheetOpen = false }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TreeAction("show", if (compact) "" else "Все", "Показать всё", Modifier.weight(1f)) {
                    componentVisibility.indices.forEach { componentVisibility[it] = true }
                }
                TreeAction("hide", if (compact) "" else "Скрыть", "Скрыть всё", Modifier.weight(1f)) {
                    componentVisibility.indices.forEach { componentVisibility[it] = false }; selectedComponent = -1
                }
                TreeAction("isolate", if (compact) "" else "Изолир.", "Изолировать выбранное", Modifier.weight(1f), selectedComponent in componentVisibility.indices) {
                    val target = selectedComponent
                    componentVisibility.indices.forEach { componentVisibility[it] = it == target }
                }
                TreeAction("hideOne", if (compact) "" else "Скрыть 1", "Скрыть выбранное", Modifier.weight(1f), selectedComponent in componentVisibility.indices) {
                    val target = selectedComponent
                    if (target in componentVisibility.indices) componentVisibility[target] = false
                    selectedComponent = -1
                }
            }
            HorizontalDivider()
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
                        treeRows.add(AssemblyTreeRow(component.componentId, AssemblyNode(component.name, index), 0))
                    }
                }
            }
    
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = treeListState) {
                itemsIndexed(treeRows, key = { _, row -> row.key }) { _, treeRow ->
                    val node = treeRow.node
                    val componentIndex = node.componentIndex
                    val component = componentIndex?.let { mesh!!.components[it] }
                    val isGroup = node.children.isNotEmpty()
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (componentIndex != null && selectedComponent == componentIndex) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f) else Color.Transparent)
                            .clickable {
                                if (isGroup) {
                                    expandedAssemblyNodes[treeRow.key] = !(expandedAssemblyNodes[treeRow.key] ?: true)
                                } else if (componentIndex != null) {
                                    if (!componentVisibility[componentIndex]) componentVisibility[componentIndex] = true
                                    selectedComponent = if (selectedComponent == componentIndex) -1 else componentIndex
                                    modelViewer?.selectComponent(selectedComponent)
                                }
                            }
                            .padding(start = (treeRow.depth.coerceAtMost(if (compact) 5 else 12) * if (compact) 10 else 16).dp, top = if (compact) 1.dp else 3.dp, bottom = if (compact) 1.dp else 3.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isGroup) {
                            Text(if ((expandedAssemblyNodes[treeRow.key] ?: true) || query.isNotEmpty()) "▾" else "▸",
                                modifier = Modifier.width(24.dp), color = MaterialTheme.colorScheme.primary)
                            Text(node.name, modifier = Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleSmall, maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                            Text("${node.children.size}", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else if (component != null && componentIndex != null) {
                            Checkbox(
                                modifier = Modifier.size(if (compact) 32.dp else 36.dp),
                                checked = componentVisibility.getOrElse(componentIndex) { true },
                                onCheckedChange = { checked ->
                                    componentVisibility[componentIndex] = checked
                                    if (!checked && selectedComponent == componentIndex) selectedComponent = -1
                                }
                            )
                            Column(Modifier.weight(1f)) {
                                Text(component.name.substringAfterLast(" / "), color = if (selectedComponent == componentIndex)
                                    MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium)
                                Text("${component.positions.size / 9} треугольников",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                component.material?.name?.takeIf { it.isNotBlank() }?.let { materialName ->
                                    Text(materialName, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (!compact && selectedComponent == componentIndex) Text("Выбрана",
                                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Row(Modifier.fillMaxSize()) {
        // Keep the existing AndroidView at a stable call site as the side panel opens or closes.
        Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 10.dp, vertical = 6.dp)) {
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
                    IconTextButton("open", "Открыть файл") { picker.launch(arrayOf("*/*")) }
                }
                Spacer(Modifier.width(4.dp))
                IconTextButton("settings", "Настройки") { settingsOpen = true }
                Spacer(Modifier.width(4.dp))
                IconTextButton("info", "Информация о файле") { fileInfoOpen = true }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                        factory = { context ->
                            StlSurfaceView(context).also { view ->
                                modelViewer = view
                                onViewerChanged(view, true)
                                view.onFramePresented = { surfaceFrameEpoch++ }
                                view.onSectionSourceChanged = { sectionSource = it }
                                view.onOrientationChanged = { x, y -> gizmoAngleX = x; gizmoAngleY = y }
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
                        onRelease = { view ->
                            view.onFramePresented = null
                            view.onSectionSourceChanged = null
                            view.onTechnicalPicked = null
                            view.cancelAnalyticWork()
                            onViewerChanged(view, false)
                        },
                        update = { view ->
                            modelViewer = view
                            view.setMesh(mesh)
                            view.onFramePresented = { surfaceFrameEpoch++ }
                            view.onSectionSourceChanged = { sectionSource = it }
                            view.onOrientationChanged = { x, y -> gizmoAngleX = x; gizmoAngleY = y }
                            view.onMeasurementPointPicked = { point ->
                                if (pendingMeasurePoint == null) pendingMeasurePoint = point
                                else {
                                    measurements = measurements + listOf(listOf(pendingMeasurePoint!!, point))
                                    pendingMeasurePoint = null
                                }
                            }
                            view.onTechnicalPicked = { hit ->
                                if(measurementMode && technicalPicking && !technicalBusy) {
                                    selectedComponent=hit.component
                                    technicalRequest=hit
                                }
                            }
                            view.onSectionPositionChanged = { position -> sectionPosition = position; sectionApplied = false }
                            // Rebind the picker on recomposition so it observes the latest selection.
                            view.onComponentPicked = { index ->
                                val nextSelection = if (selectedComponent == index) -1 else index
                                selectedComponent = nextSelection
                                modelViewer?.selectComponent(nextSelection)
                            }
                            view.setSceneBackgroundColor(viewerBackground)
                            view.setColorPalette(colorPalette)
                            view.setMonochromeColor(monochromeColor)
                            view.setExplodeConfiguration(explodeFactor, explodeAxis, explodeTarget, manualOffsets.toMap())
                            view.setMeasurementMode(measurementMode)
                            view.setTechnicalPickMode(measurementMode && technicalPicking)
                            view.setMeasurements(measurements.flatMap { it } + listOfNotNull(pendingMeasurePoint))
                            view.setSectionHatchStyle(if (hatchAutoAngle) null else hatchAngleDegrees, hatchPitchScale, hatchPattern)
                            view.setSectionPlane(sectionAxis, sectionPosition, sectionEnabled, sectionApplied, sectionAzimuth, sectionElevation)
                            view.setSectionDragMode(sectionDragMode)
                            view.setSelectedComponent(selectedComponent)
                            view.setComponentsVisible(componentVisibility.toBooleanArray())
                            view.requestInitialFrames()
                        },
                        // A completed GL frame invalidates Compose's own draw pass as well.
                        // SurfaceView pixels are composited separately from the host hierarchy.
                        modifier = Modifier.fillMaxSize().drawWithContent {
                            if (surfaceFrameEpoch >= 0) drawContent()
                        }
                    )
                if (mesh != null) {
                    // Only the six axis targets and the center flip remain here. Fit is on the bottom toolbar.
                    Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                        AxisNavigationGizmo(
                            angleX = gizmoAngleX,
                            angleY = gizmoAngleY,
                            onDirection = { direction -> modelViewer?.setAxisView(direction) },
                            onCenter = { modelViewer?.flipAxisView() }
                        )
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
                Card(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            listOf("X", "Y", "Z").forEachIndexed { index, axis ->
                                val choose = {
                                    sectionAxis = index
                                    sectionAngleOpen = false
                                    sectionPosition = sectionPosition.coerceIn(-1.2f, 1.2f)
                                    sectionApplied = false
                                    modelViewer?.setSectionPlane(index, sectionPosition, true, false, sectionAzimuth, sectionElevation)
                                    Unit
                                }
                                if (sectionAxis == index) Button(onClick = choose, modifier = Modifier.size(33.dp, 32.dp), contentPadding = PaddingValues(0.dp)) { Text(axis) }
                                else OutlinedButton(onClick = choose, modifier = Modifier.size(33.dp, 32.dp), contentPadding = PaddingValues(0.dp)) { Text(axis) }
                            }
                            val chooseAngle = {
                                if (sectionAxis != 3) {
                                    sectionAxis = 3
                                    sectionApplied = false
                                    sectionAngleOpen = true
                                    modelViewer?.setSectionPlane(3, sectionPosition, true, false, sectionAzimuth, sectionElevation)
                                } else {
                                    sectionAngleOpen = !sectionAngleOpen
                                }
                                Unit
                            }
                            if (sectionAxis == 3) Button(onClick = chooseAngle, modifier = Modifier.size(36.dp, 32.dp), contentPadding = PaddingValues(0.dp)) { Text("∠") }
                            else OutlinedButton(onClick = chooseAngle, modifier = Modifier.size(36.dp, 32.dp), contentPadding = PaddingValues(0.dp)) { Text("∠") }
                            Spacer(Modifier.weight(1f))
                            OutlinedButton(
                                onClick = {
                                    sectionDragMode = !sectionDragMode
                                    modelViewer?.setSectionDragMode(sectionDragMode)
                                },
                                modifier = Modifier.height(32.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (sectionDragMode) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                                )
                            ) { Text("Свайп", style = MaterialTheme.typography.labelSmall) }
                            IconTextButton("settings", "Настройки штриховки", modifier = Modifier.size(32.dp)) { sectionStyleOpen = true }
                            IconTextButton("?", "Как перемещать плоскость сечения", modifier = Modifier.size(32.dp)) { sectionHelpOpen = true }
                            CloseIconButton {
                                sectionEnabled = false
                                sectionAngleOpen = false
                                sectionApplied = false
                                sectionDragMode = false
                                modelViewer?.setSectionDragMode(false)
                                modelViewer?.setSectionPlane(sectionAxis, sectionPosition, false, false, sectionAzimuth, sectionElevation)
                            }
                        }
                        // Angle editing replaces the existing second row rather than opening a dialog
                        // or adding height to the accepted two-row section panel.
                        if (sectionAxis == 3 && sectionAngleOpen) {
                            Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("Азимут ${sectionAzimuth.toInt()}°", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    Slider(value = sectionAzimuth, onValueChange = { value ->
                                        sectionAzimuth = value
                                        sectionApplied = false
                                        modelViewer?.setSectionPlane(3, sectionPosition, true, false, sectionAzimuth, sectionElevation)
                                    }, valueRange = -180f..180f, modifier = Modifier.fillMaxWidth().height(24.dp)
                                        .semantics { contentDescription = "Азимут нормали секущей плоскости" })
                                }
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("Наклон ${sectionElevation.toInt()}°", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    Slider(value = sectionElevation, onValueChange = { value ->
                                        sectionElevation = value
                                        sectionApplied = false
                                        modelViewer?.setSectionPlane(3, sectionPosition, true, false, sectionAzimuth, sectionElevation)
                                    }, valueRange = -90f..90f, modifier = Modifier.fillMaxWidth().height(24.dp)
                                        .semantics { contentDescription = "Наклон нормали секущей плоскости" })
                                }
                                TextButton(onClick = { sectionAngleOpen = false }, modifier = Modifier.height(34.dp),
                                    contentPadding = PaddingValues(horizontal = 4.dp)) {
                                    Text("Положение", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                }
                            }
                        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            val positionLimit = if (sectionAxis == 3) 2.08f else 1.2f
                            Slider(value = sectionPosition, onValueChange = {
                                sectionPosition = it
                                sectionApplied = false
                                modelViewer?.setSectionPlane(sectionAxis, it, true, false, sectionAzimuth, sectionElevation)
                            }, valueRange = -positionLimit..positionLimit, modifier = Modifier.weight(1f).height(36.dp))
                            Text("${(sectionPosition * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                            Button(onClick = {
                                explodeAnimationTarget = null
                                closeAfterExplode = false
                                sectionApplied = true
                                sectionSource = if ((mesh?.stepSessionId ?: 0L) != 0L) "Расчёт…" else "Сетка"
                                modelViewer?.setSectionPlane(sectionAxis, sectionPosition, true, true, sectionAzimuth, sectionElevation)
                            }, enabled = !sectionApplied, modifier = Modifier.height(34.dp).semantics { contentDescription = "Построить сечение" },
                                contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text(if (sectionApplied) sectionSource.ifBlank { "Готово" } else "Построить", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                            IconTextButton("↺", "Сброс сечения", modifier = Modifier.size(34.dp)) {
                                sectionPosition = 0f
                                sectionApplied = false
                                modelViewer?.setSectionPlane(sectionAxis, 0f, true, false, sectionAzimuth, sectionElevation)
                            }
                        }
                    }
                }
            }

            if (measurementMode && mesh != null) {
                Card(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Измерения", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            TextButton(onClick = {
                                technicalFace=0
                                if(selectedComponent in mesh!!.components.indices || mesh!!.components.size==1) {
                                    technicalPicking=false
                                    technicalRequest=null
                                    modelViewer?.setTechnicalPickMode(false)
                                    technicalMeasurementsOpen=true
                                } else {
                                    technicalPicking=true
                                    modelViewer?.setTechnicalPickMode(true)
                                    pendingMeasurePoint=null
                                }
                            }, enabled = (mesh?.stepSessionId ?: 0L) != 0L,
                                contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text("B-Rep", style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(onClick = {
                                measurements = emptyList(); pendingMeasurePoint = null
                                modelViewer?.setMeasurements(emptyList())
                            }) { Text("Очистить") }
                            CloseIconButton { measurementMode = false; pendingMeasurePoint = null }
                        }
                        if((mesh?.stepSessionId ?: 0L) != 0L) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text(if(technicalBusy) "Проверка B-Rep…"
                                    else if(technicalPicking) "Коснитесь поверхности детали"
                                    else mesh!!.components.getOrNull(selectedComponent)?.name?.substringAfterLast(" / ") ?: "Деталь не выбрана",
                                    modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                                TextButton(onClick={
                                    technicalPicking=!technicalPicking
                                    technicalRequest=null
                                    pendingMeasurePoint=null
                                    modelViewer?.setTechnicalPickMode(technicalPicking)
                                },enabled=!technicalBusy,contentPadding=PaddingValues(horizontal=4.dp)){
                                    Text(if(technicalPicking) "Отмена" else "Выбрать грань",style=MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Text("Две точки: сетка ≈, мм (STL: единицы приняты за мм).",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (pendingMeasurePoint == null) "Выберите две точки" else "Выберите вторую точку",
                                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { showMeasurementBounds = !showMeasurementBounds }) {
                                Text(if (showMeasurementBounds) "Скрыть габариты" else "Габариты XYZ")
                            }
                        }
                        if (showMeasurementBounds) {
                            val bounds = measurementBounds
                            val exact = exactMeasurementBounds
                            Text(when {
                                exact != null -> "B-Rep, сборка: X ${technicalNumber(exact[3]-exact[0])} × Y ${technicalNumber(exact[4]-exact[1])} × Z ${technicalNumber(exact[5]-exact[2])} мм"
                                bounds != null -> "Сетка ≈: X ${measurementNumber(bounds[0])} × Y ${measurementNumber(bounds[1])} × Z ${measurementNumber(bounds[2])} мм"
                                else -> "Вычисление габаритов…"
                            }, style = MaterialTheme.typography.bodySmall)
                        }
                        pendingMeasurePoint?.let { point ->
                            Text("A (от центра сборки): X ${measurementNumber(point[0])}, Y ${measurementNumber(point[1])}, Z ${measurementNumber(point[2])} мм",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        if (measurements.isNotEmpty()) {
                            Column(Modifier.heightIn(max = 144.dp).verticalScroll(rememberScrollState())) {
                                measurements.forEachIndexed { index, pair ->
                                    val a = pair[0]; val b = pair[1]
                                    val dx = b[0] - a[0]; val dy = b[1] - a[1]; val dz = b[2] - a[2]
                                    val distance = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
                                    Text("${index + 1}. ≈ ${measurementNumber(distance)} мм",
                                        style = MaterialTheme.typography.bodyMedium)
                                    Text("ΔX ${measurementNumber(dx)}  ΔY ${measurementNumber(dy)}  ΔZ ${measurementNumber(dz)}",
                                        style = MaterialTheme.typography.bodySmall)
                                    Text("A: ${measurementNumber(a[0])}; ${measurementNumber(a[1])}; ${measurementNumber(a[2])} | B: ${measurementNumber(b[0])}; ${measurementNumber(b[1])}; ${measurementNumber(b[2])}",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            if (explodePanelOpen && mesh != null && mesh!!.components.size > 1) {
                Card(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(if (manualExplode) "Смещение детали" else "Разнесение", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            TextButton(onClick = {
                                invalidateExplodedSection()
                                manualOffsets.clear()
                                closeAfterExplode = true
                                if (explodeFactor > 0f) explodeAnimationTarget = 0f
                                else {
                                    explodeAnimationTarget = null
                                    explodePanelOpen = false
                                    closeAfterExplode = false
                                }
                            }, modifier = Modifier.height(34.dp), contentPadding = PaddingValues(horizontal = 5.dp)) { Text("Сброс") }
                            CloseIconButton {
                                explodeAnimationTarget = null
                                closeAfterExplode = false
                                explodePanelOpen = false
                            }
                        }
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            val modes = listOf("Радиал.", "X", "Y", "Z")
                            if (!manualExplode) {
                                modes.forEachIndexed { index, label ->
                                    val action = {
                                        invalidateExplodedSection()
                                        explodeAnimationTarget = null
                                        closeAfterExplode = false
                                        explodeAxis = index
                                    }
                                    if (explodeAxis == index) Button(onClick = action, modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Text(label, style = MaterialTheme.typography.labelSmall) }
                                    else OutlinedButton(onClick = action, modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Text(label, style = MaterialTheme.typography.labelSmall) }
                                }
                                OutlinedButton(
                                    onClick = {
                                        invalidateExplodedSection()
                                        explodeAnimationTarget = null
                                        closeAfterExplode = false
                                        explodeTarget = if (explodeTarget == -1) selectedComponent else -1
                                    },
                                    enabled = explodeTarget != -1 || selectedComponent in mesh!!.components.indices,
                                    modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 6.dp)
                                ) { Text(if (explodeTarget == -1) "Вся" else "1 дет.", style = MaterialTheme.typography.labelSmall) }
                            } else {
                                listOf("X","Y","Z").forEachIndexed { index, label ->
                                    if (manualAxis == index) Button(onClick = { manualAxis = index }, modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 10.dp)) { Text(label) }
                                    else OutlinedButton(onClick = { manualAxis = index }, modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 10.dp)) { Text(label) }
                                }
                            }
                            OutlinedButton(onClick = {
                                explodeAnimationTarget = null
                                closeAfterExplode = false
                                manualExplode = !manualExplode
                            }, modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 6.dp),
                                colors = ButtonDefaults.outlinedButtonColors(containerColor = if (manualExplode) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            ) { Text("Ручной", style = MaterialTheme.typography.labelSmall) }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (manualExplode) {
                                val selected = selectedComponent in mesh!!.components.indices
                                val value = manualOffsets[selectedComponent]?.get(manualAxis) ?: 0f
                                Slider(value = value, enabled = selected, onValueChange = { next ->
                                    if (selectedComponent in mesh!!.components.indices) {
                                        invalidateExplodedSection()
                                        val offsets = (manualOffsets[selectedComponent] ?: listOf(0f,0f,0f)).toMutableList()
                                        offsets[manualAxis] = next
                                        if (offsets.all { kotlin.math.abs(it) < 0.0001f }) manualOffsets.remove(selectedComponent)
                                        else manualOffsets[selectedComponent] = offsets.toList()
                                    }
                                }, valueRange = -1f..1f, modifier = Modifier.weight(1f).height(36.dp))
                                Text(if (selected) "${(value*100).toInt()}%" else "Выберите деталь", style = MaterialTheme.typography.labelSmall)
                                IconTextButton("↺", "Сброс смещения выбранной детали", enabled = selected, modifier = Modifier.size(34.dp)) {
                                    invalidateExplodedSection()
                                    manualOffsets.remove(selectedComponent)
                                }
                            } else {
                                Slider(value = explodeFactor, onValueChange = {
                                    invalidateExplodedSection()
                                    explodeAnimationTarget = null
                                    closeAfterExplode = false
                                    explodeFactor = it
                                }, valueRange = 0f..1.5f, modifier = Modifier.weight(1f).height(36.dp))
                                Text("${(explodeFactor/1.5f*100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                                TextButton(onClick = {
                                    invalidateExplodedSection()
                                    closeAfterExplode = false
                                    explodeAnimationTarget = if (explodeFactor >= 1.49f) 0f else 1.5f
                                }, modifier = Modifier.height(34.dp), contentPadding = PaddingValues(horizontal = 5.dp)) { Text("Аним.", style = MaterialTheme.typography.labelSmall) }
                            }
                        }
                        val targetName = mesh!!.components.getOrNull(if (manualExplode) selectedComponent else explodeTarget)?.name?.substringAfterLast(" / ")
                        if (targetName != null) Text(targetName, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    "explode",
                    "Взрыв-схема",
                    enabled = (mesh?.components?.size ?: 0) > 1,
                    modifier = Modifier.weight(1f)
                ) {
                    explodePanelOpen = !explodePanelOpen
                    if (explodePanelOpen) { measurementMode = false; pendingMeasurePoint = null }
                    else { explodeAnimationTarget = null; closeAfterExplode = false }
                }
                IconTextButton(
                    "section",
                    "Сечение модели",
                    enabled = mesh != null,
                    modifier = Modifier.weight(1f)
                ) {
                    sectionEnabled = !sectionEnabled
                    sectionAngleOpen = false
                    if (sectionEnabled) { explodePanelOpen = false; measurementMode = false; pendingMeasurePoint = null; explodeAnimationTarget = null; closeAfterExplode = false }
                    sectionApplied = false
                    sectionDragMode = false
                    modelViewer?.setSectionDragMode(false)
                    modelViewer?.setSectionPlane(sectionAxis, sectionPosition, sectionEnabled, false, sectionAzimuth, sectionElevation)
                }
                IconTextButton(
                    "measure",
                    "Измерить расстояние",
                    enabled = mesh != null,
                    modifier = Modifier.weight(1f)
                ) {
                    measurementMode = !measurementMode
                    if (measurementMode) {
                        explodePanelOpen = false
                        // Keep the built section so its remaining surfaces and caps can be measured.
                        sectionDragMode = false
                        modelViewer?.setSectionDragMode(false)
                    }
                    pendingMeasurePoint = null
                    modelViewer?.setMeasurementMode(measurementMode)
                }
                IconTextButton(
                    "tree",
                    "Дерево объектов",
                    enabled = (mesh?.components?.size ?: 0) > 1,
                    modifier = Modifier.weight(1f)
                ) { componentSheetOpen = !componentSheetOpen }
                IconTextButton("fit", "Вписать", enabled = mesh != null, modifier = Modifier.weight(1f)) {
                    modelViewer?.fitView()
                }
            }
        }
            if (landscapeTree && treeVisible) {
                val panelWidth = (configuration.screenWidthDp * 0.40f).coerceIn(180f, 360f).dp
                VerticalDivider(Modifier.fillMaxHeight())
                Surface(
                    modifier = Modifier.width(panelWidth).fillMaxHeight(),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    treeContent(true)
                }
            }
        }
    }

    if (sectionStyleOpen) {
        AlertDialog(
            onDismissRequest = { saveHatchStyle(); sectionStyleOpen = false },
            title = { Text("Штриховка сечения") },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Меняется только оформление среза. Контуры и пустые отверстия сохраняются.",
                        style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Автоматический угол для деталей", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = hatchAutoAngle, onCheckedChange = { hatchAutoAngle = it })
                    }
                    Text(if (hatchAutoAngle) "Угол: автоматически" else "Угол: ${hatchAngleDegrees.toInt()}°", style = MaterialTheme.typography.labelLarge)
                    Slider(value = hatchAngleDegrees, onValueChange = { hatchAngleDegrees = it }, enabled = !hatchAutoAngle,
                        valueRange = 0f..180f, steps = 35, modifier = Modifier.height(40.dp))
                    Text("Шаг: ${(hatchPitchScale*100f).toInt()}% от автоматического", style = MaterialTheme.typography.labelLarge)
                    Slider(value = hatchPitchScale, onValueChange = { hatchPitchScale = it }, valueRange = 0.5f..2f,
                        steps = 14, modifier = Modifier.height(40.dp))
                    Text("Рисунок", style = MaterialTheme.typography.labelLarge)
                    listOf("Одинарная штриховка", "Перекрёстная штриховка", "Без штриховки (контур)").forEachIndexed { index, label ->
                        Row(Modifier.fillMaxWidth().clickable { hatchPattern = index }.heightIn(min = 40.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = hatchPattern == index, onClick = { hatchPattern = index })
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Text("Различия шага между соседними деталями сохраняются. Цвет линий соответствует цвету контура.", style = MaterialTheme.typography.bodySmall)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    hatchAutoAngle = true; hatchAngleDegrees = 45f; hatchPitchScale = 1f; hatchPattern = 0
                    saveHatchStyle()
                }) { Text("По умолчанию") }
            },
            confirmButton = { TextButton(onClick = { saveHatchStyle(); sectionStyleOpen = false }) { Text("Готово") } }
        )
    }

    if (sectionHelpOpen) {
        AlertDialog(onDismissRequest = { sectionHelpOpen = false }, title = { Text("Сечение") },
            text = { Text("Включите «Свайп», чтобы перемещать секущую плоскость пальцем, или используйте ползунок. Кнопка ∠ включает наклон: азимут нормали отсчитывается от +X в XY, наклон — от XY к +Z. Плоскость меняется сразу при движении ползунков. Нажмите «Положение» или ∠ повторно, чтобы вернуться к перемещению и построению. Штриховка создаётся только по кнопке «Построить». B-Rep — сечение исходных тел STEP; «Смеш.» — часть деталей по сетке; «Сетка» — STL или резервный метод. «Лимит» — часть геометрии не построена из-за защитного ограничения.") },
            confirmButton = { TextButton(onClick = { sectionHelpOpen = false }) { Text("Понятно") } })
    }

    if (technicalMeasurementsOpen) {
        mesh?.let { current ->
            TechnicalMeasurementsDialog(current, selectedComponent, technicalFace) { technicalMeasurementsOpen = false }
        }
    }

    if (fileInfoOpen) {
        val file = selectedFile
        val currentMesh = mesh
        val token = currentMesh?.stepSessionId ?: 0L
        val queryIndex = selectedComponent.takeIf { it in (currentMesh?.components?.indices ?: IntRange.EMPTY) } ?: -1
        var brepBounds by remember(token, queryIndex) { mutableStateOf<DoubleArray?>(null) }
        var boundsLoading by remember(token, queryIndex) { mutableStateOf(token != 0L) }
        LaunchedEffect(token, queryIndex) {
            if (token != 0L) {
                try {
                    brepBounds = withContext(Dispatchers.Default) { NativeCoreBridge().stepBounds(token, queryIndex) }
                        ?.takeIf { it.size == 6 && it.all(Double::isFinite) }
                } finally { boundsLoading = false }
            }
        }
        AlertDialog(
            onDismissRequest = { fileInfoOpen = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Информация о файле", modifier = Modifier.weight(1f))
                    CloseIconButton { fileInfoOpen = false }
                }
            },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(file?.name ?: "Файл не выбран")
                    if (file != null) Text("Формат: ${FormatRegistry.labelFor(file.name)}")
                    if (loading) Text("Состояние: загрузка модели…")
                    else if (loadError != null) Text("Ошибка: $loadError", color = MaterialTheme.colorScheme.error)
                    else if (mesh != null) {
                        Text("Треугольников: ${mesh!!.triangleCount}")
                        Text("Компонентов: ${mesh!!.components.size}")
                        Text(if (token != 0L) "Геометрия: STEP/XCAF, B-Rep сохранена" else "Геометрия: треугольная сетка")
                        if (token != 0L) {
                            Text("Материалы XCAF: ${mesh!!.components.count { it.material != null }} из ${mesh!!.components.size} деталей")
                            val part = mesh!!.components.getOrNull(queryIndex)
                            if (part != null) {
                                HorizontalDivider()
                                Text(part.name.substringAfterLast(" / "), style = MaterialTheme.typography.titleSmall)
                                val material = part.material
                                if (material == null) Text("Материал: не указан в XCAF")
                                else {
                                    Text("Материал: ${material.name.ifBlank { "без названия" }}")
                                    if (material.description.isNotBlank()) Text(material.description)
                                    if (material.density > 0.0) Text("Плотность XCAF: ${String.format(java.util.Locale.getDefault(), "%.5g", material.density)} г/см³")
                                }
                            }
                            if (boundsLoading) Text("Расчёт габаритов B-Rep…")
                            else if (brepBounds == null) Text("Габариты B-Rep недоступны")
                            else brepBounds?.let { bounds ->
                                val dimensions = (0..2).map { String.format(java.util.Locale.getDefault(), "%.3f", bounds[it+3]-bounds[it]) }
                                Text("Габариты B-Rep (${if (part == null) "сборка" else "деталь"}), X × Y × Z:")
                                Text(dimensions.joinToString(" × ") + " мм")
                                Text("Исходное положение, без разнесения. Расчёт по поверхностям OCCT.", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    } else if (file != null) Text("Тип: ${file.mime}")
                }
            },
            confirmButton = {}
        )
    }

    if (settingsOpen) {
        val backgroundChoices = listOf(
            "Белый" to 0xFFFFFFFF.toInt(),
            "Светлый" to 0xFFF3F5FA.toInt(),
            "Серебристый" to 0xFFE1E6EF.toInt(),
            "Голубой" to 0xFFEAF3FA.toInt(),
            "Тёплый" to 0xFFF4EFE6.toInt(),
            "Серый" to 0xFF6D7787.toInt(),
            "Графит" to 0xFF343B49.toInt(),
            "Сине-серый" to 0xFF172235.toInt(),
            "Тёмный" to 0xFF10131B.toInt(),
            "Чёрный" to 0xFF080B12.toInt()
        )
        val monoChoices = listOf(
            "Синий" to 0xFF4388F5.toInt(), "Бирюзовый" to 0xFF00A6A6.toInt(),
            "Оранжевый" to 0xFFF08A24.toInt(), "Красный" to 0xFFE34B55.toInt(),
            "Фиолетовый" to 0xFF8B65D8.toInt(), "Графит" to 0xFF687386.toInt()
        )
        AlertDialog(
            onDismissRequest = { settingsOpen = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Настройки", modifier = Modifier.weight(1f))
                    CloseIconButton { settingsOpen = false }
                }
            },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Тема интерфейса", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = darkTheme, onClick = { onThemeChanged(true) }, label = { Text("Тёмная") })
                        FilterChip(selected = !darkTheme, onClick = { onThemeChanged(false) }, label = { Text("Светлая") })
                    }
                    HorizontalDivider()
                    Text("Внешний вид модели", style = MaterialTheme.typography.titleSmall)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(selected = colorPalette == 1, onClick = {
                            colorPalette = 1; uiPreferences.edit().putInt("model_palette", 1).apply()
                            modelViewer?.setColorPalette(1)
                        }, label = { Text("Яркая") })
                        FilterChip(selected = colorPalette == 0, onClick = {
                            colorPalette = 0; uiPreferences.edit().putInt("model_palette", 0).apply()
                            modelViewer?.setColorPalette(0)
                        }, label = { Text("Исходная") })
                        FilterChip(selected = colorPalette == 2, onClick = {
                            colorPalette = 2; uiPreferences.edit().putInt("model_palette", 2).apply()
                            modelViewer?.setColorPalette(2)
                        }, label = { Text("Тёплая") })
                        FilterChip(selected = colorPalette == 3, onClick = {
                            colorPalette = 3; uiPreferences.edit().putInt("model_palette", 3).apply()
                            modelViewer?.setColorPalette(3)
                        }, label = { Text("Одноцветная") })
                    }
                    if (colorPalette == 3) {
                        Text("Цвет одноцветной модели", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            monoChoices.forEach { (label, color) ->
                                Box(
                                    Modifier.size(34.dp).clip(CircleShape).background(Color(color))
                                        .clickable {
                                            monochromeColor = color
                                            uiPreferences.edit().putInt("mono_color", color).apply()
                                            modelViewer?.setMonochromeColor(color)
                                        }
                                )
                            }
                        }
                    }
                    HorizontalDivider()
                    Text("Цвет фона 3D-сцены", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Не зависит от темы интерфейса",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        backgroundChoices.forEach { (label, color) ->
                            FilterChip(
                                selected = viewerBackground == color,
                                onClick = { applyViewerBackground(color) },
                                label = { Text(label) }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(42.dp).clip(CircleShape).background(Color(viewerBackground)))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Пользовательский RGB", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "RGB(${backgroundRed.toInt()}, ${backgroundGreen.toInt()}, ${backgroundBlue.toInt()})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("R", modifier = Modifier.width(22.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = backgroundRed,
                            onValueChange = { value ->
                                backgroundRed = value
                                applyViewerBackground(android.graphics.Color.rgb(value.toInt(), backgroundGreen.toInt(), backgroundBlue.toInt()))
                            },
                            valueRange = 0f..255f,
                            steps = 254,
                            modifier = Modifier.weight(1f)
                        )
                        Text(backgroundRed.toInt().toString().padStart(3, '0'), modifier = Modifier.width(34.dp), style = MaterialTheme.typography.labelSmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("G", modifier = Modifier.width(22.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = backgroundGreen,
                            onValueChange = { value ->
                                backgroundGreen = value
                                applyViewerBackground(android.graphics.Color.rgb(backgroundRed.toInt(), value.toInt(), backgroundBlue.toInt()))
                            },
                            valueRange = 0f..255f,
                            steps = 254,
                            modifier = Modifier.weight(1f)
                        )
                        Text(backgroundGreen.toInt().toString().padStart(3, '0'), modifier = Modifier.width(34.dp), style = MaterialTheme.typography.labelSmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("B", modifier = Modifier.width(22.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = backgroundBlue,
                            onValueChange = { value ->
                                backgroundBlue = value
                                applyViewerBackground(android.graphics.Color.rgb(backgroundRed.toInt(), backgroundGreen.toInt(), value.toInt()))
                            },
                            valueRange = 0f..255f,
                            steps = 254,
                            modifier = Modifier.weight(1f)
                        )
                        Text(backgroundBlue.toInt().toString().padStart(3, '0'), modifier = Modifier.width(34.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = {}
        )
    }

    if (treeVisible && !landscapeTree) {
        ModalBottomSheet(onDismissRequest = { componentSheetOpen = false }, sheetState = sheetState, dragHandle = null) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(0.94f)) {
                treeContent(false)
            }
        }
    }
}


private fun projectedAxisTargets(
    cx: Float, cy: Float, scale: Float, angleX: Float, angleY: Float
): List<Triple<Int, androidx.compose.ui.geometry.Offset, Float>> {
    val rx = Math.toRadians(angleX.toDouble()).toFloat()
    val ry = Math.toRadians(angleY.toDouble()).toFloat()
    val sx = kotlin.math.sin(rx); val cxr = kotlin.math.cos(rx)
    val sy = kotlin.math.sin(ry); val cyr = kotlin.math.cos(ry)
    val axes = listOf(
        Triple(0, 1f, 0f) to 0f, Triple(1, -1f, 0f) to 0f,
        Triple(2, 0f, 1f) to 0f, Triple(3, 0f, -1f) to 0f,
        Triple(4, 0f, 0f) to 1f, Triple(5, 0f, 0f) to -1f
    )
    return axes.map { (entry, vz) ->
        val (direction, vx, vy) = entry
        val x1 = cyr * vx + sy * vz
        val z1 = -sy * vx + cyr * vz
        val y2 = cxr * vy - sx * z1
        val z2 = sx * vy + cxr * z1
        Triple(direction, androidx.compose.ui.geometry.Offset(cx + x1 * 39.6f * scale, cy - y2 * 50.4f * scale), z2)
    }
}

@Composable
private fun AxisNavigationGizmo(
    angleX: Float,
    angleY: Float,
    onDirection: (Int) -> Unit,
    onCenter: () -> Unit
) {
    val axisX = androidx.compose.ui.graphics.Color(0xFFFF626B)
    val axisY = androidx.compose.ui.graphics.Color(0xFF59C78D)
    val axisZ = androidx.compose.ui.graphics.Color(0xFF579BFF)
    Box(Modifier.size(width = 108.dp, height = 123.6.dp)) {
        androidx.compose.foundation.Canvas(
            modifier = Modifier.matchParentSize().pointerInput(angleX, angleY) {
                detectTapGestures { tap ->
                    val cx = size.width * 0.43f
                    val cy = size.height * 0.55f
                    val s = density * 0.8f
                    val dx0 = tap.x - cx
                    val dy0 = tap.y - cy
                    if (dx0 * dx0 + dy0 * dy0 <= 10f * s * 10f * s) {
                        onCenter()
                        return@detectTapGestures
                    }
                    // Both filled (positive) and outlined (negative) endpoints are actionable.
                    val targets = projectedAxisTargets(cx, cy, s, angleX, angleY)
                    val nearest = targets.sortedByDescending { it.third }.minByOrNull { (_, p, _) ->
                        val dx = tap.x - p.x; val dy = tap.y - p.y
                        dx * dx + dy * dy
                    }
                    if (nearest != null) {
                        val dx = tap.x - nearest.second.x; val dy = tap.y - nearest.second.y
                        val hitRadius = if (nearest.first % 2 == 1) 26f * s else 22f * s
                        if (dx * dx + dy * dy <= hitRadius * hitRadius) onDirection(nearest.first)
                    }
                }
            }
        ) {
            val cx = size.width * 0.43f
            val cy = size.height * 0.55f
            val s = density * 0.8f
            val center = androidx.compose.ui.geometry.Offset(cx, cy)
            val colors = listOf(axisX, axisX, axisY, axisY, axisZ, axisZ)
            val labels = listOf("X", "", "Y", "", "Z", "")
            val targets = projectedAxisTargets(cx, cy, s, angleX, angleY)
            targets.sortedBy { it.third }.forEach { (direction, point, depth) ->
                val color = colors[direction]
                drawLine(color.copy(alpha = if (depth < 0f) 0.55f else 1f), center, point, strokeWidth = 3.5f * s)
                drawCircle(
                    color.copy(alpha = if (depth < 0f) 0.72f else 1f),
                    17f * s,
                    point,
                    style = if (direction % 2 == 0) androidx.compose.ui.graphics.drawscope.Fill
                        else androidx.compose.ui.graphics.drawscope.Stroke(2.8f * s)
                )
                if (labels[direction].isNotEmpty()) {
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        this.color = android.graphics.Color.WHITE
                        textSize = 14f * s
                        textAlign = android.graphics.Paint.Align.CENTER
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                        setShadowLayer(2f * s, 0f, s, android.graphics.Color.DKGRAY)
                    }
                    drawContext.canvas.nativeCanvas.drawText(labels[direction], point.x, point.y + 5f * s, paint)
                }
            }
            drawCircle(androidx.compose.ui.graphics.Color(0xFFE8EDF5), 6f * s, center)
            drawCircle(androidx.compose.ui.graphics.Color(0xFF273342), 4f * s, center)
        }
    }
}

@Composable
private fun CloseIconButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Text("×", fontSize = 26.sp, color = MaterialTheme.colorScheme.onSurface)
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
        modifier = modifier.height(44.dp).then(Modifier.semantics { contentDescription = description }),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(2.dp),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        CadGlyph(symbol, enabled)
    }
}

@Composable
private fun TreeAction(symbol: String, shortLabel: String, description: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, enabled = enabled,
        modifier = modifier.height(36.dp).semantics { contentDescription = description },
        contentPadding = PaddingValues(2.dp)
    ) {
        CadGlyph(symbol, enabled, Modifier.size(17.dp))
        if (shortLabel.isNotEmpty()) Text(shortLabel, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun CadGlyph(symbol: String, enabled: Boolean = true, modifier: Modifier = Modifier.size(26.dp)) {
    val ink = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    val blue = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.38f)
    val face = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 1f else 0.38f)
    androidx.compose.foundation.Canvas(modifier) {
        val u = minOf(size.width, size.height) / 32f
        fun pt(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(x: Float, y: Float, xx: Float, yy: Float, color: Color = ink, width: Float = 1.8f) =
            drawLine(color, pt(x,y), pt(xx,yy), strokeWidth = width*u, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        fun polygon(coords: FloatArray, fill: Color, outline: Color = ink) {
            val shape = Path()
            shape.moveTo(coords[0]*u, coords[1]*u)
            for (i in 2 until coords.size step 2) shape.lineTo(coords[i]*u, coords[i+1]*u)
            shape.close()
            drawPath(shape, fill)
            drawPath(shape, outline, style = Stroke(1.5f*u))
        }
        fun cube(x: Float, y: Float, s: Float) {
            polygon(floatArrayOf(x,y+s*0.25f,x+s*0.5f,y,x+s,y+s*0.25f,x+s*0.5f,y+s*0.5f),face)
            polygon(floatArrayOf(x,y+s*0.25f,x+s*0.5f,y+s*0.5f,x+s*0.5f,y+s,x,y+s*0.75f),face)
            polygon(floatArrayOf(x+s*0.5f,y+s*0.5f,x+s,y+s*0.25f,x+s,y+s*0.75f,x+s*0.5f,y+s),blue.copy(alpha=blue.alpha*0.65f))
        }
        fun square(x: Float,y: Float,w: Float, color: Color = face) {
            drawRect(color,pt(x,y),Size(w*u,w*u))
            drawRect(ink,pt(x,y),Size(w*u,w*u),style=Stroke(1.4f*u))
        }
        when (symbol) {
            "open" -> {
                polygon(floatArrayOf(3f,9f,12f,9f,15f,6f,28f,6f,28f,26f,3f,26f),face)
                polygon(floatArrayOf(3f,13f,30f,13f,26f,26f,3f,26f),blue.copy(alpha=blue.alpha*0.65f))
            }
            "tree" -> {
                line(16f,10f,16f,17f,blue); line(5f,17f,27f,17f,blue)
                for (x in listOf(5f,16f,27f)) line(x,17f,x,22f,blue)
                square(12f,3f,8f,blue); for(x in listOf(1f,12f,23f)) square(x,22f,8f)
            }
            "explode" -> {
                cube(1f,13f,9f); cube(11f,5f,11f); cube(22f,13f,9f)
                line(10f,20f,13f,18f,blue,1.3f); line(19f,18f,22f,20f,blue,1.3f)
            }
            "section" -> {
                // Approved catalogue: solid isometric cube with a round bore on the blue face.
                polygon(floatArrayOf(3f,9f,16f,1.8f,29f,9f,16f,16.2f),face)
                polygon(floatArrayOf(16f,16.2f,29f,9f,29f,23f,16f,30.2f),face)
                polygon(floatArrayOf(3f,9f,16f,16.2f,16f,30.2f,3f,23f),blue)
                val bore = Path().apply {
                    moveTo(6.6f*u,14.4f*u)
                    cubicTo(3.9f*u,15.2f*u,5.1f*u,22.0f*u,9.3f*u,24.5f*u)
                    cubicTo(13.9f*u,27.2f*u,14.7f*u,21.8f*u,11.3f*u,17.1f*u)
                    cubicTo(9.8f*u,15.0f*u,8.0f*u,14.0f*u,6.6f*u,14.4f*u)
                    close()
                }
                drawPath(bore, ink.copy(alpha = ink.alpha * 0.8f))
                drawPath(bore, ink, style=Stroke(1.4f*u))
            }
            "measure" -> {
                // Approved catalogue: diagonal ruler with one graduated edge.
                polygon(floatArrayOf(2.5f,22f,22f,2.5f,29.5f,10f,10f,29.5f),face)
                for (i in 0..4) {
                    val x=5.8f+i*3.8f
                    val y=18.7f-i*3.8f
                    val len=if(i%2==0) 4f else 2.8f
                    line(x,y,x+len,y+len,ink,1.65f)
                }
            }
            "fit" -> {
                cube(10f,10f,12f)
                for (x in listOf(3f,29f)) for (y in listOf(3f,29f)) {
                    line(x,y,x+(if(x<16f) 7f else -7f),y,blue,2.4f)
                    line(x,y,x,y+(if(y<16f) 7f else -7f),blue,2.4f)
                }
            }
            "settings" -> {
                for (i in 0..7) {
                    val t=i*Math.PI/4.0
                    val c=kotlin.math.cos(t).toFloat(); val s=kotlin.math.sin(t).toFloat()
                    line(16f+c*10f,16f+s*10f,16f+c*14f,16f+s*14f,ink,4f)
                }
                drawCircle(face,11f*u,pt(16f,16f)); drawCircle(ink,11f*u,pt(16f,16f),style=Stroke(1.7f*u))
                drawCircle(blue,5.4f*u,pt(16f,16f),style=Stroke(2.4f*u))
            }
            "info", "?" -> {
                drawCircle(blue,13f*u,pt(16f,16f),style=Stroke(2f*u))
                if (symbol == "info") {
                    drawCircle(ink,1.7f*u,pt(16f,10f)); line(16f,15f,16f,23f,ink,2.6f)
                } else {
                    drawArc(ink,200f,230f,false,pt(11f,7f),Size(10f*u,10f*u),style=Stroke(2f*u))
                    line(16f,17f,16f,21f,ink); drawCircle(ink,1.3f*u,pt(16f,25f))
                }
            }
            "show", "hide", "hideOne", "isolate" -> {
                polygon(floatArrayOf(2f,16f,9f,9f,16f,7f,23f,9f,30f,16f,23f,23f,16f,25f,9f,23f),face)
                drawCircle(blue,5f*u,pt(16f,16f))
                if(symbol=="hide"||symbol=="hideOne") line(5f,28f,27f,4f,ink,2.5f)
                if(symbol=="isolate") { line(2f,4f,9f,4f,blue);line(2f,4f,2f,10f,blue);line(30f,28f,23f,28f,blue);line(30f,28f,30f,22f,blue) }
            }
            "↺" -> {
                // Continuous counterclockwise reset arrow, tangent arrowhead at its endpoint.
                drawArc(blue,-140f,-310f,false,pt(5f,5f),Size(22f*u,22f*u),
                    style=Stroke(2.4f*u, cap=androidx.compose.ui.graphics.StrokeCap.Round))
                line(16f,5f,22f,0.8f,blue,2.4f)
                line(16f,5f,22f,9.2f,blue,2.4f)
            }
        }
    }
}

private fun measurementNumber(value: Float): String =
    String.format(java.util.Locale.getDefault(), "%.2f", value)

private fun measurementExtents(mesh: MeshData): FloatArray? {
    val lower = FloatArray(3) { Float.POSITIVE_INFINITY }
    val upper = FloatArray(3) { Float.NEGATIVE_INFINITY }
    for (component in mesh.components) {
        val vertices = component.positions
        for (i in vertices.indices step 3) {
            if (i + 2 >= vertices.size) break
            for (axis in 0..2) {
                val value = vertices[i + axis]
                if (!value.isFinite()) return null
                lower[axis] = minOf(lower[axis], value)
                upper[axis] = maxOf(upper[axis], value)
            }
        }
    }
    if (lower.any { !it.isFinite() } || upper.any { !it.isFinite() }) return null
    return FloatArray(3) { (upper[it] - lower[it]) * mesh.modelUnitsPerSceneUnit }
}
