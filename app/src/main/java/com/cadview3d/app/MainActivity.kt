package com.cadview3d.app

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val nativeVersion = runCatching { NativeCoreBridge().version() }
            .getOrDefault("Native core unavailable")
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CADViewHome(nativeVersion) { uri -> describeFile(contentResolver, uri) }
            }
        }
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
private fun CADViewHome(nativeVersion: String, onOpen: (Uri) -> PickedFile) {
    var selected by remember { mutableStateOf<PickedFile?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) selected = runCatching { onOpen(uri) }.getOrNull()
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        LazyColumn(
            Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text("CADView 3D", style = MaterialTheme.typography.headlineLarge)
                Text("Мобильный просмотрщик CAD и 3D-моделей",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                Button(onClick = { picker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth()) { Text("Открыть 3D-файл") }
            }
            item {
                Card {
                    Column(Modifier.padding(16.dp)) {
                        Text("Выбранный файл", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        val file = selected
                        if (file == null) Text("Файл ещё не выбран") else {
                            Text(file.name, style = MaterialTheme.typography.titleSmall)
                            Text("Формат: ${FormatRegistry.labelFor(file.name)}")
                            Text("MIME: ${file.mime}")
                            Text("На следующем этапе файл будет передан соответствующему геометрическому загрузчику.")
                        }
                    }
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
                Text("Версия 0.1.0 · Android ARM64", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
