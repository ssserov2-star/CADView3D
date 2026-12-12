package com.cadview3d.app

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class MeshComponent(
    val name: String,
    val positions: FloatArray,
    val normals: FloatArray,
    val color: FloatArray,
    val componentId: String = "",
    val material: StepMaterial? = null
)

data class MeshData(
    val components: List<MeshComponent>,
    val assemblyTree: List<AssemblyNode> = emptyList(),
    // STEP coordinates are millimetres in the imported OCCT model; STL is conventionally treated as mm.
    val modelUnitsPerSceneUnit: Float = 1f,
    val modelOrigin: FloatArray = floatArrayOf(0f, 0f, 0f),
    val stepSessionId: Long = 0L
) {

    val triangleCount: Int get() = components.sumOf { it.positions.size / 9 }
}

data class AssemblyNode(val name: String, val componentIndex: Int? = null, val children: List<AssemblyNode> = emptyList())

data class StepMaterial(
    val name: String,
    val description: String,
    val density: Double,
    val densityName: String,
    val densityType: String
)

data class StepNativeComponent @JvmOverloads constructor(
    val name: String, val positions: FloatArray, val color: FloatArray,
    val componentId: String = "", val material: StepMaterial? = null
)

data class StepNativeModel(val sessionId: Long, val components: Array<StepNativeComponent>)

object StlLoader {
    private val palette = arrayOf(
        floatArrayOf(0.35f, 0.68f, 0.95f),
        floatArrayOf(0.95f, 0.55f, 0.32f),
        floatArrayOf(0.42f, 0.78f, 0.58f),
        floatArrayOf(0.76f, 0.55f, 0.92f),
        floatArrayOf(0.94f, 0.78f, 0.35f),
        floatArrayOf(0.35f, 0.78f, 0.78f),
        floatArrayOf(0.92f, 0.48f, 0.62f),
        floatArrayOf(0.68f, 0.72f, 0.82f)
    )

    fun fromRawPositions(raw: FloatArray): MeshData =
        fromRawComponents(arrayOf(raw), listOf("Модель"))

    fun fromRawComponents(rawComponents: Array<FloatArray>, names: List<String> = emptyList(), colors: Array<FloatArray> = emptyArray(), componentIds: List<String> = emptyList(), materials: List<StepMaterial?> = emptyList(), stepSessionId: Long = 0L): MeshData {
        require(rawComponents.isNotEmpty()) { "В файле не найдена геометрия" }
        require(rawComponents.all { it.isNotEmpty() && it.size % 9 == 0 && it.all { value -> value.isFinite() } }) {
            "Одна из деталей содержит некорректную треугольную сетку"
        }

        var minX = Float.POSITIVE_INFINITY
        var minY = minX
        var minZ = minX
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = maxX
        var maxZ = maxX
        for (raw in rawComponents) {
            for (i in raw.indices step 3) {
                minX = min(minX, raw[i])
                minY = min(minY, raw[i + 1])
                minZ = min(minZ, raw[i + 2])
                maxX = max(maxX, raw[i])
                maxY = max(maxY, raw[i + 1])
                maxZ = max(maxZ, raw[i + 2])
            }
        }
        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        val cz = (minZ + maxZ) / 2f
        val extent = max(maxX - minX, max(maxY - minY, maxZ - minZ)).coerceAtLeast(1e-6f)
        val scale = 2.4f / extent

        val components = rawComponents.mapIndexed { index, raw ->
            val positions = FloatArray(raw.size)
            val normals = FloatArray(raw.size)
            for (i in raw.indices step 9) {
                for (v in 0..2) {
                    val p = i + v * 3
                    positions[p] = (raw[p] - cx) * scale
                    positions[p + 1] = (raw[p + 1] - cy) * scale
                    positions[p + 2] = (raw[p + 2] - cz) * scale
                }
                val ax = positions[i + 3] - positions[i]
                val ay = positions[i + 4] - positions[i + 1]
                val az = positions[i + 5] - positions[i + 2]
                val bx = positions[i + 6] - positions[i]
                val by = positions[i + 7] - positions[i + 1]
                val bz = positions[i + 8] - positions[i + 2]
                val nx = ay * bz - az * by
                val ny = az * bx - ax * bz
                val nz = ax * by - ay * bx
                val length = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-12f)
                for (v in 0..2) {
                    val p = i + v * 3
                    normals[p] = nx / length
                    normals[p + 1] = ny / length
                    normals[p + 2] = nz / length
                }
            }
            MeshComponent(
                name = names.getOrNull(index) ?: "Деталь ${index + 1}",
                positions = positions,
                normals = normals,
                color = colors.getOrNull(index)?.takeIf { it.size >= 3 && it.take(3).all { value -> value.isFinite() } }?.copyOf() ?: palette[index % palette.size].copyOf(),
                componentId = componentIds.getOrNull(index)?.takeIf { it.isNotBlank() } ?: "mesh:$index",
                material = materials.getOrNull(index)
            )
        }
        val tree = buildAssemblyTree(names, components.size, componentIds)
        return MeshData(components, tree, extent / 2.4f, floatArrayOf(cx, cy, cz), stepSessionId)
    }

    private class MutableAssemblyNode(val name: String) {
        val children = linkedMapOf<String, MutableAssemblyNode>()
        val componentIndices = mutableListOf<Int>()
    }

    private fun buildAssemblyTree(names: List<String>, componentCount: Int, componentIds: List<String>): List<AssemblyNode> {
        if (names.isEmpty()) return emptyList()
        val roots = linkedMapOf<String, MutableAssemblyNode>()
        repeat(componentCount) { index ->
            val path = names.getOrNull(index).orEmpty().split(" / ").filter { it.isNotBlank() }
                .ifEmpty { listOf("Деталь ${index + 1}") }
            var siblings = roots
            var current: MutableAssemblyNode? = null
            // XCAF occurrence paths distinguish siblings with the same display name.
            // Fall back to the old name hierarchy when there is no native identity.
            val occurrencePath = componentIds.getOrNull(index)?.split('/')
                ?.takeIf { it.firstOrNull() == "xcaf" && it.size == path.size + 2 }
                ?.drop(1)?.dropLast(1)
            for ((depth, segment) in path.withIndex()) {
                val key = occurrencePath?.get(depth) ?: segment
                current = siblings.getOrPut(key) { MutableAssemblyNode(segment) }
                siblings = current.children
            }
            current?.componentIndices?.add(index)
        }
        fun freeze(node: MutableAssemblyNode): List<AssemblyNode> {
            val children = node.children.values.flatMap { freeze(it) }
            val leaves = node.componentIndices.map { AssemblyNode(node.name, componentIndex = it) }
            return if (children.isEmpty()) leaves else listOf(AssemblyNode(node.name, children = children + leaves))
        }
        return roots.values.flatMap { freeze(it) }
    }

    fun load(input: InputStream): MeshData {
        val bytes = input.use { it.readBytes() }
        require(bytes.isNotEmpty()) { "Файл пустой" }
        val raw = if (isBinary(bytes)) parseBinary(bytes) else parseAscii(bytes)
        require(raw.isNotEmpty()) { "В STL не найдены треугольники" }
        return fromRawPositions(raw.toFloatArray())
    }

    private fun isBinary(bytes: ByteArray): Boolean {
        if (bytes.size < 84) return false
        val count = ByteBuffer.wrap(bytes, 80, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        return count > 0 && 84L + count * 50L <= bytes.size.toLong()
    }

    private fun parseBinary(bytes: ByteArray): MutableList<Float> {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(80)
        val count = buffer.int.toLong() and 0xffffffffL
        require(count in 1..2_000_000L) { "Слишком большой STL-файл" }
        val result = ArrayList<Float>((count * 9L).toInt())
        repeat(count.toInt()) {
            buffer.position(buffer.position() + 12)
            repeat(9) { result.add(buffer.float) }
            buffer.short
        }
        return result
    }

    private fun parseAscii(bytes: ByteArray): MutableList<Float> {
        val text = bytes.toString(Charsets.UTF_8)
        val regex = Regex("vertex\\s+([-+0-9.eE]+)\\s+([-+0-9.eE]+)\\s+([-+0-9.eE]+)", RegexOption.IGNORE_CASE)
        val vertices = regex.findAll(text).mapNotNull { m ->
            runCatching {
                floatArrayOf(m.groupValues[1].toFloat(), m.groupValues[2].toFloat(), m.groupValues[3].toFloat())
            }.getOrNull()
        }.toList()
        require(vertices.size >= 3) { "Не удалось прочитать ASCII STL" }
        val result = ArrayList<Float>((vertices.size / 3) * 9)
        for (i in 0 until vertices.size - 2 step 3) {
            for (v in 0..2) for (axis in 0..2) result.add(vertices[i + v][axis])
        }
        return result
    }
}
