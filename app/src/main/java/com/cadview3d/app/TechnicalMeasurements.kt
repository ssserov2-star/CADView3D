package com.cadview3d.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sqrt

internal fun technicalNumber(value: Double): String =
    String.format(java.util.Locale.getDefault(), "%.3f", if (abs(value) < 0.0005) 0.0 else value)

private data class Feature(
    val kind: Int, val id: Int, val radius: Double, val length: Double,
    val center: List<Double>, val axis: List<Double>, val sweep: Double, val radial: Int
) {
    val key: String get() = "$kind:$id"
    val title: String get() = when (kind) {
        1 -> "Цилиндр $id"
        2 -> "Круговое ребро $id"
        else -> "Прямое ребро $id"
    }
}

private data class HoleSegment(val group: Int,val type: Int,val count: Int,val span: Double,val diameter: Double,val length: Double,val center: List<Double>,val axis: List<Double>)
private data class HoleResult(val segments: List<HoleSegment>,val limited: Boolean,val unsupported: Boolean)
private fun decodeHoles(raw: DoubleArray?): HoleResult? {
    if(raw==null || raw.size<2 || (raw.size-2)%12!=0 || raw.any{!it.isFinite()})return null
    return HoleResult((2 until raw.size step 12).map { i -> HoleSegment(raw[i].toInt(),raw[i+1].toInt(),raw[i+2].toInt(),raw[i+3],raw[i+4],raw[i+5],(i+6..i+8).map{raw[it]},(i+9..i+11).map{raw[it]}) },raw[0]!=0.0,raw[1]!=0.0)
}

private data class FeatureResult(val features: List<Feature>, val truncated: Boolean, val unreadable: Int)
private fun decodeFeatures(raw: DoubleArray?): FeatureResult? {
    if (raw == null || raw.size < 2 || (raw.size - 2) % 12 != 0 || raw.any { !it.isFinite() }) return null
    val features = (2 until raw.size step 12).map { i ->
        Feature(raw[i].toInt(),raw[i+1].toInt(),raw[i+2],raw[i+3],
            (i+4..i+6).map { raw[it] },(i+7..i+9).map { raw[it] },raw[i+10],raw[i+11].toInt())
    }
    if (features.any { it.kind !in 1..3 || it.id <= 0 || it.length < 0 || it.radius < 0 }) return null
    return FeatureResult(features,raw[0] != 0.0,raw[1].toInt())
}

private fun parallelAxisDistance(a: Feature, b: Feature): Double? {
    val u=a.axis; val v=b.axis
    val cx=u[1]*v[2]-u[2]*v[1]; val cy=u[2]*v[0]-u[0]*v[2]; val cz=u[0]*v[1]-u[1]*v[0]
    if (sqrt(cx*cx+cy*cy+cz*cz)>1e-8) return null
    val dx=b.center[0]-a.center[0]; val dy=b.center[1]-a.center[1]; val dz=b.center[2]-a.center[2]
    val x=dy*u[2]-dz*u[1]; val y=dz*u[0]-dx*u[2]; val z=dx*u[1]-dy*u[0]
    return sqrt(x*x+y*y+z*z)
}

@Composable
internal fun TechnicalMeasurementsDialog(mesh: MeshData, selectedComponent: Int, onDismiss: () -> Unit) {
    if (mesh.components.isEmpty() || mesh.stepSessionId == 0L) return
    var index by remember(mesh) { mutableIntStateOf(selectedComponent.takeIf { it in mesh.components.indices } ?: 0) }
    var requestedIndex by remember(mesh,index) { mutableStateOf((index+1).toString()) }
    var filter by remember(mesh,index) { mutableIntStateOf(1) }
    var selectedAxes by remember(mesh,index) { mutableStateOf<List<String>>(emptyList()) }
    var result by remember(mesh,index) { mutableStateOf<FeatureResult?>(null) }
    var bounds by remember(mesh,index) { mutableStateOf<DoubleArray?>(null) }
    var loading by remember(mesh,index) { mutableStateOf(true) }
    var holes by remember(mesh,index) { mutableStateOf<HoleResult?>(null) }
    var holesLoading by remember(mesh,index) { mutableStateOf(false) }
    var holesQueried by remember(mesh,index) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(mesh,index,filter) {
        if(filter==4 && !holesQueried) {
            holesLoading=true
            try {
                holes=withContext(Dispatchers.Default) { decodeHoles(NativeCoreBridge().stepHoles(mesh.stepSessionId,index)) }
                holesQueried=true
            } finally { holesLoading=false }
        }
    }
    LaunchedEffect(mesh,index) {
        val selected=index
        val data=withContext(Dispatchers.Default) {
            val bridge=NativeCoreBridge()
            val features=decodeFeatures(bridge.stepFeatures(mesh.stepSessionId,selected))
            val exact=bridge.stepBounds(mesh.stepSessionId,selected)?.takeIf { it.size==6 && it.all(Double::isFinite) }
            features to exact
        }
        result=data.first
        bounds=data.second
        loading=false
    }
    LaunchedEffect(index,filter) { listState.scrollToItem(0) }
    val all=result?.features.orEmpty()
    val shown=all.filter { it.kind==filter }
    val axes=selectedAxes.mapNotNull { key -> all.find { it.key==key } }
    AlertDialog(
        onDismissRequest=onDismiss,
        title={ Text("Технические измерения B-Rep") },
        text={
            Column(Modifier.fillMaxWidth(), verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Text("Исходные координаты STEP, мм; без разнесения. Размеры по аналитической топологии.", style=MaterialTheme.typography.bodySmall)
                Text(mesh.components[index].name, style=MaterialTheme.typography.titleSmall, maxLines=2, overflow=TextOverflow.Ellipsis)
                if(mesh.components.size>1) {
                    Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                        TextButton(onClick={index--},enabled=index>0,contentPadding=PaddingValues(horizontal=4.dp)){Text("‹")}
                        OutlinedTextField(value=requestedIndex,onValueChange={requestedIndex=it.filter(Char::isDigit).take(7)},singleLine=true,
                            label={Text("Деталь / ${mesh.components.size}")},modifier=Modifier.weight(1f))
                        TextButton(onClick={requestedIndex.toIntOrNull()?.let { index=(it-1).coerceIn(mesh.components.indices) }},
                            enabled=requestedIndex.toIntOrNull()!=null,contentPadding=PaddingValues(horizontal=4.dp)){Text("OK")}
                        TextButton(onClick={index++},enabled=index<mesh.components.lastIndex,contentPadding=PaddingValues(horizontal=4.dp)){Text("›")}
                    }
                }
                bounds?.let { b -> Text("X × Y × Z: "+(0..2).joinToString(" × ") { technicalNumber(b[it+3]-b[it]) }+" мм",
                    style=MaterialTheme.typography.bodyMedium) }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                    listOf("Цилиндры" to 1,"Дуги" to 2,"Прямые" to 3,"Отверстия" to 4).forEach { (name,kind) ->
                        FilterChip(selected=filter==kind,onClick={filter=kind},label={Text(name,style=MaterialTheme.typography.labelSmall)})
                    }
                }
                if(axes.size==2 && filter!=4) {
                    val distance=parallelAxisDistance(axes[0],axes[1])
                    Text(if(distance==null) "Оси не параллельны; межосевое расстояние в этом режиме не определено."
                        else "Межосевое расстояние: ${technicalNumber(distance)} мм",
                        style=MaterialTheme.typography.titleSmall)
                    TextButton(onClick={selectedAxes=emptyList()},contentPadding=PaddingValues(0.dp)){Text("Сброс выбора осей")}
                }
                if(filter==4) {
                    when {
                        holesLoading || !holesQueried -> Text("Проверка стенок и торцов…")
                        holes==null -> Text("Распознавание недоступно.",color=MaterialTheme.colorScheme.error)
                        else -> {
                            val data=holes!!
                            if(data.limited) Text("Превышен лимит распознавания.",color=MaterialTheme.colorScheme.error)
                            if(data.unsupported) Text("Часть геометрии не поддерживается (например, несколько тел).",style=MaterialTheme.typography.bodySmall)
                            val groups=data.segments.groupBy{it.group}.values.toList()
                            Text("Найдено кандидатов: ${groups.size}",style=MaterialTheme.typography.bodySmall)
                            if(groups.isEmpty())Text("Полные цилиндрические стенки отверстий не распознаны.")
                            LazyColumn(Modifier.heightIn(max=300.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                items(groups,key={it.first().group}){ group ->
                                    val first=group.first()
                                    Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
                                        val distinctDiameters=group.map{technicalNumber(it.diameter)}.distinct().size
                                        val step=if(distinctDiameters>1)"Ступенчатое, " else ""
                                        val type=when(first.type){
                                            1 -> "сквозное"
                                            2 -> "глухое"
                                            3 -> "замкнутая полость"
                                            else -> "тип не определён"
                                        }
                                        Text("${first.group}. $step$type",style=MaterialTheme.typography.titleSmall)
                                        if(first.type==2)Text("Глубина: ${technicalNumber(first.span)} мм")
                                        else if(first.type==1)Text("Длина канала: ${technicalNumber(first.span)} мм")
                                        else Text("Осевая протяжённость: ${technicalNumber(first.span)} мм")
                                        group.forEachIndexed { i,s ->
                                            Text("${i+1}: Ø ${technicalNumber(s.diameter)} мм · длина ${technicalNumber(s.length)} мм")
                                            Text("Центр XYZ: "+s.center.joinToString("; "){technicalNumber(it)}+" мм",style=MaterialTheme.typography.bodySmall)
                                        }
                                        Text("Ось XYZ: "+first.axis.joinToString("; "){technicalNumber(it)},style=MaterialTheme.typography.bodySmall)
                                        HorizontalDivider()
                                    }
                                }
                            }
                            Text("Распознаются полные цилиндрические стенки с круговыми торцами. Не все отверстия могут быть найдены.",style=MaterialTheme.typography.labelSmall)
                        }
                    }
                } else when {
                    loading -> Text("Чтение топологии…")
                    result==null -> Text("Аналитические параметры недоступны.",color=MaterialTheme.colorScheme.error)
                    else -> {
                        if(result?.truncated==true) Text("Список ограничен защитным лимитом.",color=MaterialTheme.colorScheme.error)
                        if((result?.unreadable ?: 0)>0) Text("Не удалось прочитать элементов: ${result?.unreadable}.",style=MaterialTheme.typography.bodySmall)
                        Text("Найдено: ${shown.size}. "+if(filter==1) "Выберите до двух параллельных осей." else "Отдельные топологические рёбра.",style=MaterialTheme.typography.bodySmall)
                        if(shown.isEmpty()) Text("Элементы этого типа отсутствуют.")
                        LazyColumn(Modifier.heightIn(max=300.dp),state=listState,verticalArrangement=Arrangement.spacedBy(5.dp)) {
                            items(shown,key={it.key}) { feature ->
                                Column {
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        Text(feature.title,modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                                        if(feature.kind!=3) Checkbox(checked=feature.key in selectedAxes,onCheckedChange={ checked ->
                                            selectedAxes=if(!checked) selectedAxes-feature.key else (selectedAxes+feature.key).takeLast(2)
                                        })
                                    }
                                    if(feature.kind!=3) Text("Ø ${technicalNumber(feature.radius*2)} мм · R ${technicalNumber(feature.radius)} мм")
                                    if(feature.kind==1) {
                                        Text("Осевая протяжённость: ${technicalNumber(feature.length)} мм")
                                        Text("Охват: ${technicalNumber(Math.toDegrees(feature.sweep))}° · "+when(feature.radial){
                                            -1 -> "нормаль внутрь"
                                            1 -> "нормаль наружу"
                                            else -> "ориентация не определена"
                                        },style=MaterialTheme.typography.bodySmall)
                                    } else Text("Длина ребра: ${technicalNumber(feature.length)} мм")
                                    Text("Центр XYZ: "+feature.center.joinToString("; "){technicalNumber(it)}+" мм",style=MaterialTheme.typography.bodySmall)
                                    Text("Направление XYZ: "+feature.axis.joinToString("; "){technicalNumber(it)},style=MaterialTheme.typography.bodySmall)
                                    HorizontalDivider()
                                }
                            }
                        }
                    }
                }
                if(filter==1) Text("Протяжённость цилиндра не равна автоматически глубине отверстия. Один цилиндр или дуга могут быть частью общей поверхности.",style=MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton={TextButton(onClick=onDismiss){Text("Готово")}}
    )
}
