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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
    var selectedComponent by remember(mesh) { mutableIntStateOf(-1) }
    val componentVisibility = remember(mesh) {
        mutableStateListOf<Boolean>().apply {
            repeat(mesh?.components?.size ?: 0) { add(true) }
        }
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
                            val components = NativeCoreBridge().loadStepComponents(temp.absolutePath)
                            if (components.isEmpty()) throw IllegalArgumentException("OCCT не смог прочитать STEP или в нём нет геометрии")
                            StlLoader.fromRawComponents(components)
                        } finally {
                            temp.delete()
                        }
                    }
                    else -> null
                }
            }
        } catch (e: Exception) {
            loadError = e.message ?: "Ошибка чтения 3D-файла"
        } finally {
            loading = false
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("CADView 3D", style = MaterialTheme.typography.titleLarge)
                    Text("Мобильный CAD-просмотрщик", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(onClick = { picker.launch(arrayOf("*/*")) }) {
                    Text("Открыть файл")
                }
            }

            Spacer(Modifier.height(6.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp)) {
                    val file = selectedFile
                    if (file == null) {
                        Text("Выберите STL или STEP-файл", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium)
                        val details = when {
                            loading -> "Загрузка модели…"
                            loadError != null -> "Ошибка: $loadError"
                            mesh != null -> "${FormatRegistry.labelFor(file.name)} · ${mesh!!.triangleCount} треугольников · ${mesh!!.components.size} компонентов"
                            else -> "${FormatRegistry.labelFor(file.name)} · ${file.mime}"
                        }
                        Text(details, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (loadError != null) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(onClick = { modelViewer?.setView(ModelView.FRONT) }) { Text("Спереди") }
                OutlinedButton(onClick = { modelViewer?.setView(ModelView.TOP) }) { Text("Сверху") }
                OutlinedButton(onClick = { modelViewer?.setView(ModelView.SIDE) }) { Text("Сбоку") }
                OutlinedButton(onClick = { modelViewer?.setView(ModelView.ISOMETRIC) }) { Text("Изометрия") }
                OutlinedButton(onClick = { modelViewer?.resetView() }) { Text("Сброс") }
            }

            Spacer(Modifier.height(4.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (mesh != null) {
                    AndroidView(
                        factory = { context -> StlSurfaceView(context, mesh!!).also { modelViewer = it } },
                        update = { view ->
                            modelViewer = view
                            view.selectComponent(selectedComponent)
                            componentVisibility.forEachIndexed { index, visible ->
                                view.setComponentVisible(index, visible)
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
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

            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { componentSheetOpen = true },
                    enabled = (mesh?.components?.size ?: 0) > 1,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Компоненты · ${mesh?.components?.size ?: 0}", maxLines = 1)
                }
                OutlinedButton(onClick = { modelViewer?.resetView() }) { Text("Вписать") }
            }
        }
    }

    if (componentSheetOpen && mesh != null && mesh!!.components.size > 1) {
        ModalBottomSheet(
            onDismissRequest = { componentSheetOpen = false },
            sheetState = sheetState
        ) {
            Column(
                Modifier.fillMaxWidth().fillMaxHeight(0.82f).padding(horizontal = 16.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Компоненты сборки", style = MaterialTheme.typography.titleLarge)
                        Text("${mesh!!.components.size} деталей",
                            style = MaterialTheme.typography.bodySmall,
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
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(onClick = {
                        componentVisibility.indices.forEach { componentVisibility[it] = true }
                    }) { Text("Показать все") }
                    TextButton(onClick = {
                        componentVisibility.indices.forEach { componentVisibility[it] = false }
                    }) { Text("Скрыть все") }
                }
                val filteredComponents = mesh!!.components.mapIndexed { index, component ->
                    index to component
                }.filter { (_, component) ->
                    component.name.contains(componentSearch.trim(), ignoreCase = true)
                }
                Text("Найдено: ${filteredComponents.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    itemsIndexed(filteredComponents, key = { _, entry -> entry.first }) { _, entry ->
                        val index = entry.first
                        val component = entry.second
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    selectedComponent = if (selectedComponent == index) -1 else index
                                    modelViewer?.selectComponent(selectedComponent)
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = componentVisibility.getOrElse(index) { true },
                                onCheckedChange = { checked ->
                                    componentVisibility[index] = checked
                                    modelViewer?.setComponentVisible(index, checked)
                                }
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    component.name,
                                    color = if (selectedComponent == index)
                                        MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface
                                )
                                Text("${component.positions.size / 9} треугольников",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (selectedComponent == index) {
                                Text("Выбрана", color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
