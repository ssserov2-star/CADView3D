package com.cadview3d.app

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

@Composable
private fun CADViewHome(nativeVersion: String, resolver: ContentResolver, cacheDir: File) {
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var selectedFile by remember { mutableStateOf<PickedFile?>(null) }
    var mesh by remember { mutableStateOf<MeshData?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var modelViewer by remember(mesh) { mutableStateOf<StlSurfaceView?>(null) }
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
        LazyColumn(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Text("CADView 3D", style = MaterialTheme.typography.headlineLarge)
                Text("Мобильный просмотрщик CAD и 3D-моделей", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                Button(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Открыть 3D-файл")
                }
            }
            item {
                Card {
                    Column(Modifier.padding(16.dp)) {
                        Text("Выбранный файл", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        val file = selectedFile
                        if (file == null) Text("Файл ещё не выбран") else {
                            Text(file.name, style = MaterialTheme.typography.titleSmall)
                            Text("Формат: ${FormatRegistry.labelFor(file.name)}")
                            Text("MIME: ${file.mime}")
                            when {
                                loading -> Text("Загрузка модели и построение сетки…")
                                loadError != null -> Text("Ошибка: $loadError", color = MaterialTheme.colorScheme.error)
                                mesh != null -> {
                                    Text("Треугольников: ${mesh!!.triangleCount}")
                                    Text("Компонентов: ${mesh!!.components.size}")
                                }
                                FormatRegistry.labelFor(file.name) != "STL" ->
                                    Text("Просмотр этого формата будет добавлен на следующем этапе.")
                            }
                        }
                    }
                }
            }
            if (mesh != null) {
                item {
                    Text("3D-просмотр", style = MaterialTheme.typography.titleLarge)
                    Text("Вращение — одним пальцем · Масштаб и перемещение — двумя",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(onClick = { modelViewer?.setView(ModelView.FRONT) }) { Text("Спереди") }
                        OutlinedButton(onClick = { modelViewer?.setView(ModelView.TOP) }) { Text("Сверху") }
                        OutlinedButton(onClick = { modelViewer?.setView(ModelView.SIDE) }) { Text("Сбоку") }
                        OutlinedButton(onClick = { modelViewer?.setView(ModelView.ISOMETRIC) }) { Text("Изометрия") }
                        Button(onClick = { modelViewer?.resetView() }) { Text("Сброс") }
                    }
                    AndroidView(
                        factory = { context -> StlSurfaceView(context, mesh!!).also { modelViewer = it } },
                        update = { modelViewer = it },
                        modifier = Modifier.fillMaxWidth().height(360.dp)
                    )
                }
            }
            item { Text("Поддерживаемые форматы", style = MaterialTheme.typography.titleLarge) }
            items(FormatRegistry.formats) { format ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(format.extensions)
                    Text(format.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Spacer(Modifier.height(8.dp))
                Text("Native core: $nativeVersion", style = MaterialTheme.typography.labelSmall)
                Text("Версия 0.1.x · Android ARM64", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
