package com.cadview3d.app

import kotlin.math.roundToLong

/**
 * Splits triangle soup into independent shells using shared undirected edges.
 * A shared vertex alone does not join two bodies, which avoids merging parts
 * that merely touch at a corner. Original triangle order and coordinates survive.
 */
internal object SectionBodySplitter {
    private data class VertexKey(val x: Long, val y: Long, val z: Long) : Comparable<VertexKey> {
        override fun compareTo(other: VertexKey): Int =
            compareValuesBy(this, other, VertexKey::x, VertexKey::y, VertexKey::z)
    }
    private data class EdgeKey(val a: VertexKey, val b: VertexKey)
    private const val QUANTIZATION = 100_000.0
    private const val MAX_SPLIT_TRIANGLES = 180_000

    fun split(positions: FloatArray): List<FloatArray> {
        if (positions.size % 9 != 0 || positions.any { !it.isFinite() }) return emptyList()
        if (positions.size < 18) return listOf(positions)
        val triangleCount = positions.size / 9
        // Keep CPU and temporary-map use bounded on very large imported meshes.
        if (triangleCount > MAX_SPLIT_TRIANGLES) return listOf(positions)

        fun vertex(offset: Int) = VertexKey(
            (positions[offset] * QUANTIZATION).roundToLong(),
            (positions[offset + 1] * QUANTIZATION).roundToLong(),
            (positions[offset + 2] * QUANTIZATION).roundToLong()
        )
        fun edge(a: VertexKey, b: VertexKey) =
            if (a <= b) EdgeKey(a, b) else EdgeKey(b, a)

        val parent = IntArray(triangleCount) { it }
        val rank = ByteArray(triangleCount)
        fun root(value: Int): Int {
            var current = value
            while (parent[current] != current) {
                parent[current] = parent[parent[current]]
                current = parent[current]
            }
            return current
        }
        fun join(first: Int, second: Int) {
            var a = root(first)
            var b = root(second)
            if (a == b) return
            if (rank[a] < rank[b]) { val swap = a; a = b; b = swap }
            parent[b] = a
            if (rank[a] == rank[b]) rank[a] = (rank[a] + 1).toByte()
        }

        // Track ambiguous edges separately: do not weld non-manifold contacts.
        val firstTriangleByEdge = HashMap<EdgeKey, Int>(triangleCount * 2)
        val secondTriangleByEdge = HashMap<EdgeKey, Int>()
        for (triangle in 0 until triangleCount) {
            val base = triangle * 9
            val a = vertex(base)
            val b = vertex(base + 3)
            val c = vertex(base + 6)
            for (key in arrayOf(edge(a, b), edge(b, c), edge(c, a))) {
                if (key.a == key.b) continue
                val previous = firstTriangleByEdge.putIfAbsent(key, triangle)
                if (previous != null && previous != triangle) {
                    if (secondTriangleByEdge.putIfAbsent(key, triangle) != null) secondTriangleByEdge[key] = -1
                }
            }
        }

        for ((key, second) in secondTriangleByEdge) {
            if (second >= 0) join(firstTriangleByEdge.getValue(key), second)
        }
        val groups = LinkedHashMap<Int, MutableList<Int>>()
        for (triangle in 0 until triangleCount) {
            groups.getOrPut(root(triangle)) { ArrayList() }.add(triangle)
        }
        if (groups.size <= 1) return listOf(positions)
        return groups.values.map { triangles ->
            val body = FloatArray(triangles.size * 9)
            var target = 0
            for (triangle in triangles) {
                val source = triangle * 9
                positions.copyInto(body, target, source, source + 9)
                target += 9
            }
            body
        }
    }
}
