package com.cadview3d.app

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class MeshData(val positions: FloatArray, val normals: FloatArray) {
    val triangleCount: Int get() = positions.size / 9
}

object StlLoader {
    fun fromRawPositions(raw: FloatArray): MeshData {
        require(raw.isNotEmpty() && raw.size % 9 == 0) { "В файле не найдена корректная треугольная сетка" }
        return normalize(raw.toFloatArray())
    }

    fun load(input: InputStream): MeshData {
        val bytes = input.use { it.readBytes() }
        require(bytes.isNotEmpty()) { "Файл пустой" }
        val raw = if (isBinary(bytes)) parseBinary(bytes) else parseAscii(bytes)
        require(raw.isNotEmpty()) { "В STL не найдены треугольники" }
        return normalize(raw)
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
            buffer.position(buffer.position() + 12) // normal from file; recompute it from vertices
            repeat(9) { result.add(buffer.float) }
            buffer.short // attribute byte count
        }
        return result
    }

    private fun parseAscii(bytes: ByteArray): MutableList<Float> {
        val text = bytes.toString(Charsets.UTF_8)
        val regex = Regex("vertex\\s+([-+0-9.eE]+)\\s+([-+0-9.eE]+)\\s+([-+0-9.eE]+)", RegexOption.IGNORE_CASE)
        val vertices = regex.findAll(text).mapNotNull { m ->
            runCatching { floatArrayOf(m.groupValues[1].toFloat(), m.groupValues[2].toFloat(), m.groupValues[3].toFloat()) }.getOrNull()
        }.toList()
        require(vertices.size >= 3) { "Не удалось прочитать ASCII STL" }
        val result = ArrayList<Float>((vertices.size / 3) * 9)
        for (i in 0 until vertices.size - 2 step 3) {
            for (v in 0..2) for (axis in 0..2) result.add(vertices[i + v][axis])
        }
        return result
    }

    private fun normalize(raw: FloatArray): MeshData {
        val vertexCount = raw.size / 3
        var minX = Float.POSITIVE_INFINITY; var minY = minX; var minZ = minX
        var maxX = Float.NEGATIVE_INFINITY; var maxY = maxX; var maxZ = maxX
        for (i in 0 until vertexCount) {
            val x = raw[i * 3]; val y = raw[i * 3 + 1]; val z = raw[i * 3 + 2]
            minX = min(minX, x); minY = min(minY, y); minZ = min(minZ, z)
            maxX = max(maxX, x); maxY = max(maxY, y); maxZ = max(maxZ, z)
        }
        val cx = (minX + maxX) / 2f; val cy = (minY + maxY) / 2f; val cz = (minZ + maxZ) / 2f
        val extent = max(maxX - minX, max(maxY - minY, maxZ - minZ)).coerceAtLeast(1e-6f)
        val scale = 2.4f / extent
        val positions = FloatArray(raw.size)
        val normals = FloatArray(raw.size)
        for (i in 0 until vertexCount step 3) {
            val p = i * 3
            for (v in 0..2) {
                positions[p + v * 3] = (raw[p + v * 3] - cx) * scale
                positions[p + v * 3 + 1] = (raw[p + v * 3 + 1] - cy) * scale
                positions[p + v * 3 + 2] = (raw[p + v * 3 + 2] - cz) * scale
            }
            val ax = positions[p + 3] - positions[p]
            val ay = positions[p + 4] - positions[p + 1]
            val az = positions[p + 5] - positions[p + 2]
            val bx = positions[p + 6] - positions[p]
            val by = positions[p + 7] - positions[p + 1]
            val bz = positions[p + 8] - positions[p + 2]
            val nx = ay * bz - az * by
            val ny = az * bx - ax * bz
            val nz = ax * by - ay * bx
            val length = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-12f)
            for (v in 0..2) {
                normals[p + v * 3] = nx / length
                normals[p + v * 3 + 1] = ny / length
                normals[p + v * 3 + 2] = nz / length
            }
        }
        return MeshData(positions, normals)
    }
}
