package com.cadview3d.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalConfiguration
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
internal fun TechnicalMeasurementsDialog(mesh: MeshData, selectedComponent: Int, pickedFace: Int = 0, onDismiss: () -> Unit) {
    if(mesh.components.isEmpty() || mesh.stepSessionId==0L)return
    var index by remember(mesh,selectedComponent) { mutableIntStateOf(selectedComponent.takeIf{it in mesh.components.indices} ?: 0) }
    var requestedIndex by remember(mesh,index) { mutableStateOf((index+1).toString()) }
    var filter by remember(mesh,index) { mutableIntStateOf(1) }
    var selectedAxes by remember(mesh,index) { mutableStateOf<List<String>>(emptyList()) }
    var expanded by remember(mesh,index) { mutableStateOf<Set<String>>(emptySet()) }
    var highlight by remember(mesh,index) { mutableIntStateOf(if(index==selectedComponent) pickedFace else 0) }
    var result by remember(mesh,index) { mutableStateOf<FeatureResult?>(null) }
    var bounds by remember(mesh,index) { mutableStateOf<DoubleArray?>(null) }
    var loading by remember(mesh,index) { mutableStateOf(true) }
    var holes by remember(mesh,index) { mutableStateOf<HoleResult?>(null) }
    var holesLoading by remember(mesh,index) { mutableStateOf(false) }
    var holesQueried by remember(mesh,index) { mutableStateOf(false) }
    val listState=rememberLazyListState()
    fun toggle(key: String) { expanded=if(key in expanded) expanded-key else expanded+key }
    LaunchedEffect(mesh,index,filter) {
        if(filter==4 && !holesQueried) {
            holesLoading=true
            try {
                holes=withContext(Dispatchers.Default){decodeHoles(NativeCoreBridge().stepHoles(mesh.stepSessionId,index))}
                holesQueried=true
            } finally { holesLoading=false }
        }
    }
    LaunchedEffect(mesh,index) {
        val data=withContext(Dispatchers.Default) {
            val bridge=NativeCoreBridge()
            decodeFeatures(bridge.stepFeatures(mesh.stepSessionId,index)) to
                bridge.stepBounds(mesh.stepSessionId,index)?.takeIf{it.size==6&&it.all(Double::isFinite)}
        }
        result=data.first
        bounds=data.second
        loading=false
    }
    val all=result?.features.orEmpty()
    val shown=all.filter{it.kind==filter}.let { list ->
        if(filter==1 && highlight>0) list.sortedByDescending{it.id==highlight} else list
    }
    LaunchedEffect(index,filter) { listState.scrollToItem(0) }
    val axes=selectedAxes.mapNotNull{key->all.find{it.key==key}}
    val maxHeight=(LocalConfiguration.current.screenHeightDp-32).coerceAtLeast(160).dp
    Dialog(onDismissRequest=onDismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(modifier=Modifier.padding(horizontal=10.dp).widthIn(max=640.dp).fillMaxWidth().heightIn(max=maxHeight),
            shape=MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("Измерения B-Rep",modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                    TextButton(onClick=onDismiss,contentPadding=PaddingValues(horizontal=6.dp)){Text("Готово")}
                }
                Text(mesh.components[index].name.substringAfterLast(" / "),style=MaterialTheme.typography.titleSmall,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                if(mesh.components.size>1) {
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick={index--},enabled=index>0,contentPadding=PaddingValues(0.dp)){Text("‹")}
                        OutlinedTextField(value=requestedIndex,onValueChange={requestedIndex=it.filter(Char::isDigit).take(7)},
                            singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
                            modifier=Modifier.widthIn(max=100.dp),textStyle=MaterialTheme.typography.bodyMedium)
                        Text("/ ${mesh.components.size}",style=MaterialTheme.typography.bodySmall)
                        TextButton(onClick={requestedIndex.toIntOrNull()?.let{index=(it-1).coerceIn(mesh.components.indices)}},
                            enabled=(requestedIndex.toIntOrNull() ?: 0) in 1..mesh.components.size,contentPadding=PaddingValues(horizontal=4.dp)){Text("OK")}
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick={index++},enabled=index<mesh.components.lastIndex,contentPadding=PaddingValues(0.dp)){Text("›")}
                    }
                }
                // Two compact rows fit even a narrow portrait screen, with no hidden tab.
                // All other details are in one lazy scrolling region, including warnings.
                listOf(listOf("Цилиндры" to 1,"Дуги" to 2),listOf("Рёбра" to 3,"Отверстия" to 4)).forEach{row->
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        row.forEach{(name,kind)->
                            val modifier=Modifier.weight(1f).height(32.dp)
                            if(filter==kind)Button(onClick={filter=kind},modifier=modifier,contentPadding=PaddingValues(2.dp)){
                                Text(name,style=MaterialTheme.typography.labelMedium,maxLines=1)
                            } else OutlinedButton(onClick={filter=kind},modifier=modifier,contentPadding=PaddingValues(2.dp)){
                                Text(name,style=MaterialTheme.typography.labelMedium,maxLines=1)
                            }
                        }
                    }
                }
                LazyColumn(Modifier.weight(1f,fill=false).fillMaxWidth(),state=listState,verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    item(key="summary") {
                        Text("Исходные координаты STEP, мм · без разнесения",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        bounds?.let{b->Text("X × Y × Z: "+(0..2).joinToString(" × "){technicalNumber(b[it+3]-b[it])}+" мм",style=MaterialTheme.typography.bodyMedium)}
                        if(filter!=4 && axes.size==2) {
                            val distance=parallelAxisDistance(axes[0],axes[1])
                            Text(if(distance==null)"Оси не параллельны" else "Межосевое: ${technicalNumber(distance)} мм",style=MaterialTheme.typography.titleSmall)
                            TextButton(onClick={selectedAxes=emptyList()},contentPadding=PaddingValues(0.dp)){Text("Сброс осей")}
                        }
                        if(highlight>0 && filter==1)Text(if(shown.any{it.id==highlight})"Выбрана цилиндрическая грань $highlight" else if(loading)"Поиск грани…" else "Грань вне доступного списка",style=MaterialTheme.typography.labelSmall)
                    }
                    if(filter==4) {
                        val data=holes
                        if(holesLoading || !holesQueried)item{Text("Проверка стенок и торцов…")}
                        else if(data==null)item{Text("Распознавание недоступно.",color=MaterialTheme.colorScheme.error)}
                        else {
                            val groups=data.segments.groupBy{it.group}.values.toList()
                            item {
                                if(data.limited)Text("Превышен лимит распознавания.",color=MaterialTheme.colorScheme.error)
                                if(data.unsupported)Text("Часть геометрии не поддерживается.",style=MaterialTheme.typography.bodySmall)
                                Text("Найдено: ${groups.size}",style=MaterialTheme.typography.bodySmall)
                                if(groups.isEmpty())Text("Полные цилиндрические стенки отверстий не распознаны.")
                            }
                            items(groups,key={"hole:"+it.first().group}){group->
                                val first=group.first()
                                val key="hole:"+first.group
                                val isExpanded=key in expanded
                                val type=when(first.type){1->"Сквозное";2->"Глухое";3->"Замкнутая полость";else->"Тип не определён"}
                                Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(2.dp)){
                                    Row(Modifier.fillMaxWidth().clickable{toggle(key)},verticalAlignment=Alignment.CenterVertically){
                                        Text("${first.group}. "+if(group.map{technicalNumber(it.diameter)}.distinct().size>1)"Ступенчатое · $type" else type,
                                            modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                                        Text(if(isExpanded)"⌃" else "⌄")
                                    }
                                    Text((when(first.type){2->"Глубина: ";1->"Длина канала: ";else->"Осевая протяжённость: "})+technicalNumber(first.span)+" мм",style=MaterialTheme.typography.bodyMedium)
                                    group.forEachIndexed{i,s->
                                        Text("${i+1}: Ø ${technicalNumber(s.diameter)} · L ${technicalNumber(s.length)} мм",style=MaterialTheme.typography.bodyMedium)
                                        if(isExpanded)Text("Центр XYZ: "+s.center.joinToString("; "){technicalNumber(it)},style=MaterialTheme.typography.bodySmall)
                                    }
                                    if(isExpanded)Text("Ось XYZ: "+first.axis.joinToString("; "){technicalNumber(it)},style=MaterialTheme.typography.bodySmall)
                                    HorizontalDivider()
                                }
                            }
                            item{Text("Полные цилиндрические стенки; не все типы отверстий поддерживаются.",style=MaterialTheme.typography.labelSmall)}
                        }
                    } else {
                        if(loading)item{Text("Чтение топологии…")}
                        else if(result==null)item{Text("Аналитические параметры недоступны.",color=MaterialTheme.colorScheme.error)}
                        else {
                            item{
                                if(result?.truncated==true)Text("Список ограничен защитным лимитом.",color=MaterialTheme.colorScheme.error)
                                if((result?.unreadable ?: 0)>0)Text("Не прочитано: ${result?.unreadable}",style=MaterialTheme.typography.bodySmall)
                                Text("Найдено: ${shown.size}"+if(filter==1||filter==2)" · можно выбрать две оси" else "",style=MaterialTheme.typography.bodySmall)
                                if(shown.isEmpty())Text("Элементы этого типа отсутствуют.")
                            }
                            items(shown,key={it.key}){feature->
                                val isExpanded=feature.key in expanded
                                val picked=feature.kind==1 && feature.id==highlight
                                Column(Modifier.fillMaxWidth().padding(vertical=2.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        Text(feature.title+if(picked)" · выбрано" else "",modifier=Modifier.weight(1f).clickable{toggle(feature.key)},
                                            style=MaterialTheme.typography.titleSmall,color=if(picked)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                                        Text(if(isExpanded)"⌃" else "⌄",modifier=Modifier.clickable{toggle(feature.key)}.padding(8.dp))
                                        if(feature.kind!=3)Checkbox(checked=feature.key in selectedAxes,onCheckedChange={checked->
                                            selectedAxes=if(!checked)selectedAxes-feature.key else (selectedAxes+feature.key).takeLast(2)
                                        })
                                    }
                                    if(feature.kind!=3)Text("Ø ${technicalNumber(feature.radius*2)} · R ${technicalNumber(feature.radius)} мм",style=MaterialTheme.typography.titleMedium)
                                    Text((if(feature.kind==1)"Осевая длина: " else "Длина ребра: ")+technicalNumber(feature.length)+" мм",style=MaterialTheme.typography.bodyMedium)
                                    if(isExpanded) {
                                        if(feature.kind==1)Text("Охват: ${technicalNumber(Math.toDegrees(feature.sweep))}° · "+when(feature.radial){-1->"нормаль внутрь";1->"нормаль наружу";else->"ориентация не определена"},style=MaterialTheme.typography.bodySmall)
                                        Text("Центр XYZ: "+feature.center.joinToString("; "){technicalNumber(it)}+" мм",style=MaterialTheme.typography.bodySmall)
                                        Text("Направление XYZ: "+feature.axis.joinToString("; "){technicalNumber(it)},style=MaterialTheme.typography.bodySmall)
                                    }
                                    HorizontalDivider()
                                }
                            }
                            if(filter==1)item{Text("Осевая длина цилиндра не обязательно является глубиной отверстия.",style=MaterialTheme.typography.labelSmall)}
                        }
                    }
                }
            }
        }
    }
}
