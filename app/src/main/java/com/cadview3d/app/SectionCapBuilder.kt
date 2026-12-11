package com.cadview3d.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.floor

/**
 * Builds a planar cap from a triangle-soup mesh section.
 *
 * Only closed, degree-two intersection loops are filled. The scanline tessellator
 * uses the even-odd rule, so nested loops (holes) remain empty and concave loops
 * are supported without assuming convex geometry.
 */
internal object SectionCapBuilder {
    private const val EPSILON = 1e-5f
    private const val WELD_TOLERANCE = 2e-6f
    private const val MAX_TRIANGLES = 400_000
    private const val MAX_SEGMENTS = 120_000
    private const val MAX_SCAN_WORK = 8_000_000L
    private const val MAX_OUTPUT_FLOATS = 1_500_000
    private data class Point3(val x: Float, val y: Float, val z: Float)
    private data class Point2(val x: Float, val y: Float)
    private data class Cell(val x: Long, val y: Long)
    private data class Segment(val a: Int, val b: Int)
    private data class Edge2(val a: Point2, val b: Point2) {
        fun xAt(y: Float): Float {
            val dy = b.y - a.y
            if (abs(dy) <= WELD_TOLERANCE) return (a.x + b.x) * 0.5f
            return a.x + (b.x - a.x) * ((y - a.y) / dy)
        }
    }

    fun build(
        trianglePositions: FloatArray,
        axis: Int,
        planePosition: Float,
        offsetX: Float,
        offsetY: Float,
        offsetZ: Float
    ): FloatArray {
        if (trianglePositions.size < 9 || trianglePositions.size % 9 != 0) return FloatArray(0)
        if (trianglePositions.size / 9 > MAX_TRIANGLES) return FloatArray(0)
        if (!planePosition.isFinite() || !offsetX.isFinite() || !offsetY.isFinite() || !offsetZ.isFinite()) return FloatArray(0)
        // Reject corrupt/non-finite mesh coordinates before they reach key generation,
        // contour traversal, scanline sorting, or the OpenGL vertex buffer.
        if (trianglePositions.any { !it.isFinite() }) return FloatArray(0)
        val sectionAxis = axis.coerceIn(0, 2)
        val points = ArrayList<Point2>()
        val buckets = HashMap<Cell, MutableList<Int>>()
        val segments = LinkedHashSet<Segment>()
        // Weld endpoints in adjacent spatial cells as well as in the same cell.
        // This avoids breaking loops when equivalent floating-point intersections
        // land on opposite sides of a rounding boundary.
        fun vertex(p: Point3): Int {
            val q = project(p, sectionAxis)
            val ix = floor(q.x.toDouble() / WELD_TOLERANCE).toLong()
            val iy = floor(q.y.toDouble() / WELD_TOLERANCE).toLong()
            var best = -1
            var bestDistance = WELD_TOLERANCE * WELD_TOLERANCE
            for (dx in -1L..1L) for (dy in -1L..1L) {
                for (id in buckets[Cell(ix + dx, iy + dy)].orEmpty()) {
                    val px = points[id].x - q.x
                    val py = points[id].y - q.y
                    val d = px * px + py * py
                    if (d <= bestDistance) { bestDistance = d; best = id }
                }
            }
            if (best >= 0) return best
            val id = points.size
            points.add(q)
            buckets.getOrPut(Cell(ix, iy)) { ArrayList(1) }.add(id)
            return id
        }

        fun coordinate(p: Point3): Float = when (sectionAxis) {
            1 -> p.y
            2 -> p.z
            else -> p.x
        }

        var i = 0
        while (i + 8 < trianglePositions.size) {
            val triangle = arrayOf(
                Point3(trianglePositions[i] + offsetX, trianglePositions[i + 1] + offsetY, trianglePositions[i + 2] + offsetZ),
                Point3(trianglePositions[i + 3] + offsetX, trianglePositions[i + 4] + offsetY, trianglePositions[i + 5] + offsetZ),
                Point3(trianglePositions[i + 6] + offsetX, trianglePositions[i + 7] + offsetY, trianglePositions[i + 8] + offsetZ)
            )
            val distances = triangle.map { coordinate(it) - planePosition }
            val hasPositive = distances.any { it > EPSILON }
            val hasNegative = distances.any { it < -EPSILON }
            val onPlaneCount = distances.count { abs(it) <= EPSILON }
            if ((hasPositive && hasNegative) || (onPlaneCount >= 2 && (hasPositive || hasNegative))) {
                val hits = ArrayList<Point3>(3)
                for (edge in 0..2) {
                    val a = triangle[edge]
                    val b = triangle[(edge + 1) % 3]
                    val da = distances[edge]
                    val db = distances[(edge + 1) % 3]
                    if (abs(da) <= EPSILON) hits.add(a)
                    if ((da < -EPSILON && db > EPSILON) || (da > EPSILON && db < -EPSILON)) {
                        val t = da / (da - db)
                        hits.add(
                            Point3(
                                a.x + (b.x - a.x) * t,
                                a.y + (b.y - a.y) * t,
                                a.z + (b.z - a.z) * t
                            )
                        )
                    }
                }
                val uniqueHits = hits.map { vertex(it) }.distinct()
                if (uniqueHits.size == 2) {
                    val a = uniqueHits[0]
                    val b = uniqueHits[1]
                    segments.add(Segment(minOf(a, b), maxOf(a, b)))
                    if (segments.size > MAX_SEGMENTS) return FloatArray(0)
                }
            }
            i += 9
        }
        if (segments.size < 3) return FloatArray(0)

        // Consume edges rather than marking an entire connected component visited.
        // At a shared vertex, several independent closed loops may meet.
        val adjacency = Array(points.size) { linkedSetOf<Int>() }
        for (segment in segments) {
            adjacency[segment.a].add(segment.b)
            adjacency[segment.b].add(segment.a)
        }
        // Open dangling chains are not material boundaries. Peel them first.
        val pending = ArrayDeque<Int>()
        for (id in adjacency.indices) if (adjacency[id].size == 1) pending.add(id)
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (adjacency[id].size != 1) continue
            val other = adjacency[id].first()
            adjacency[id].clear()
            adjacency[other].remove(id)
            if (adjacency[other].size == 1) pending.add(other)
        }

        val loops = ArrayList<List<Point2>>()
        // Starting odd-degree paths first preserves remaining closed cycles even
        // when an imperfect mesh has an ambiguous junction.
        val starts = adjacency.indices.sortedBy { adjacency[it].size % 2 == 0 }
        val stack = ArrayList<Int>()
        val stackIndex = IntArray(points.size) { -1 }
        for (start in starts) {
            while (adjacency[start].isNotEmpty()) {
                stack.add(start)
                stackIndex[start] = 0
                while (stack.isNotEmpty()) {
                    val current = stack.last()
                    val next = adjacency[current].firstOrNull()
                    if (next == null) {
                        stackIndex[current] = -1
                        stack.removeAt(stack.lastIndex)
                        continue
                    }
                    adjacency[current].remove(next)
                    adjacency[next].remove(current)
                    val previousIndex = stackIndex[next]
                    if (previousIndex >= 0) {
                        val polygon = stack.subList(previousIndex, stack.size).map { points[it] }
                        if (polygon.size >= 3 && abs(signedArea(polygon)) > EPSILON * EPSILON) {
                            loops.add(polygon)
                        }
                        while (stack.lastIndex > previousIndex) {
                            stackIndex[stack.removeAt(stack.lastIndex)] = -1
                        }
                    } else {
                        stackIndex[next] = stack.size
                        stack.add(next)
                    }
                }
            }
        }
        if (loops.isEmpty()) return FloatArray(0)
        return tessellate(loops, sectionAxis, planePosition)
    }

    private fun project(p: Point3, axis: Int): Point2 = when (axis) {
        0 -> Point2(p.y, p.z)
        1 -> Point2(p.x, p.z)
        else -> Point2(p.x, p.y)
    }

    private fun signedArea(points: List<Point2>): Float {
        var area = 0f
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            area += a.x * b.y - b.x * a.y
        }
        return area * 0.5f
    }

    private fun tessellate(loops: List<List<Point2>>, axis: Int, plane: Float): FloatArray {
        val yValues = loops.flatten().map { it.y }.sorted()
        val levels = ArrayList<Float>()
        for (value in yValues) {
            if (levels.isEmpty() || abs(value - levels.last()) > WELD_TOLERANCE) levels.add(value)
        }
        val edges = loops.flatMap { polygon ->
            polygon.indices.map { index -> Edge2(polygon[index], polygon[(index + 1) % polygon.size]) }
        }
        if (levels.size.toLong() * edges.size.toLong() > MAX_SCAN_WORK) return FloatArray(0)
        val output = ArrayList<Float>()

        fun emit(x: Float, y: Float): Boolean {
            if (output.size + 18 > MAX_OUTPUT_FLOATS) return false
            when (axis) {
                0 -> { output.add(plane); output.add(x); output.add(y) }
                1 -> { output.add(x); output.add(plane); output.add(y) }
                else -> { output.add(x); output.add(y); output.add(plane) }
            }
            return true
        }

        for (level in 0 until levels.lastIndex) {
            val y0 = levels[level]
            val y1 = levels[level + 1]
            if (y1 - y0 <= WELD_TOLERANCE) continue
            val middle = (y0 + y1) * 0.5f
            val crossings = edges.filter { edge ->
                (edge.a.y <= middle && edge.b.y > middle) ||
                    (edge.b.y <= middle && edge.a.y > middle)
            }.sortedBy { it.xAt(middle) }
            if (crossings.size < 2 || crossings.size % 2 != 0) continue

            for (pair in crossings.indices step 2) {
                val left = crossings[pair]
                val right = crossings[pair + 1]
                val lx0 = left.xAt(y0)
                val lx1 = left.xAt(y1)
                val rx0 = right.xAt(y0)
                val rx1 = right.xAt(y1)
                if (max(rx0 - lx0, rx1 - lx1) <= WELD_TOLERANCE) continue
                // Two triangles form a scanline trapezoid. The even-odd pairing
                // naturally leaves nested holes unfilled.
                if (!emit(lx0, y0) || !emit(rx0, y0) || !emit(rx1, y1) ||
                    !emit(lx0, y0) || !emit(rx1, y1) || !emit(lx1, y1)) return FloatArray(0)
            }
        }
        return output.toFloatArray()
    }
}
