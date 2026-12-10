package com.cadview3d.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Builds a planar cap from a triangle-soup mesh section.
 *
 * Only closed, degree-two intersection loops are filled. The scanline tessellator
 * uses the even-odd rule, so nested loops (holes) remain empty and concave loops
 * are supported without assuming convex geometry.
 */
internal object SectionCapBuilder {
    private const val EPSILON = 1e-5f
    private const val KEY_SCALE = 100000f
    private const val MAX_TRIANGLES = 400_000
    private const val MAX_SEGMENTS = 120_000
    private const val MAX_SCAN_WORK = 8_000_000L
    private const val MAX_OUTPUT_FLOATS = 1_500_000
    private data class Point3(val x: Float, val y: Float, val z: Float)
    private data class Point2(val x: Float, val y: Float)
    private data class Edge2(val a: Point2, val b: Point2) {
        fun xAt(y: Float): Float {
            val dy = b.y - a.y
            if (abs(dy) <= EPSILON) return (a.x + b.x) * 0.5f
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
        val segments = ArrayList<Pair<Point3, Point3>>()
        val seenSegments = HashSet<String>()

        fun coordinate(p: Point3): Float = when (sectionAxis) {
            1 -> p.y
            2 -> p.z
            else -> p.x
        }
        fun key(p: Point3): String =
            "${(p.x * KEY_SCALE).roundToLong()},${(p.y * KEY_SCALE).roundToLong()},${(p.z * KEY_SCALE).roundToLong()}"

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
                val uniqueHits = hits.distinctBy { key(it) }
                if (uniqueHits.size == 2) {
                    val a = uniqueHits[0]
                    val b = uniqueHits[1]
                    val ka = key(a)
                    val kb = key(b)
                    val segmentKey = if (ka < kb) "$ka|$kb" else "$kb|$ka"
                    if (seenSegments.add(segmentKey)) {
                        if (segments.size >= MAX_SEGMENTS) return FloatArray(0)
                        segments.add(a to b)
                    }
                }
            }
            i += 9
        }
        if (segments.size < 3) return FloatArray(0)

        val adjacency = HashMap<String, MutableList<String>>()
        val points = HashMap<String, Point3>()
        for ((a, b) in segments) {
            val ka = key(a)
            val kb = key(b)
            points[ka] = a
            points[kb] = b
            adjacency.getOrPut(ka) { ArrayList(2) }.add(kb)
            adjacency.getOrPut(kb) { ArrayList(2) }.add(ka)
        }

        val visited = HashSet<String>()
        val loops = ArrayList<List<Point2>>()
        for (start in adjacency.keys) {
            if (start in visited) continue
            val component = ArrayList<String>()
            val queue = ArrayDeque<String>()
            queue.add(start)
            visited.add(start)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                component.add(current)
                for (next in adjacency[current].orEmpty()) {
                    if (visited.add(next)) queue.add(next)
                }
            }
            // Prefer closed cycles even when imported triangle soups contain a
            // non-manifold junction (degree > 2). At a junction continue along the
            // edge with the smallest change of direction instead of discarding the
            // entire connected contour.
            val ordered = ArrayList<Point3>()
            val first = component.first()
            var previous: String? = null
            var current = first
            var closed = false
            var steps = 0
            while (steps <= component.size * 2) {
                if (current == first && ordered.isNotEmpty()) {
                    closed = true
                    break
                }
                val currentPoint = points.getValue(current)
                ordered.add(currentPoint)
                val candidates = adjacency[current].orEmpty().filter { it != previous }
                if (candidates.isEmpty()) break
                val next = if (previous == null || candidates.size == 1) {
                    candidates.first()
                } else {
                    val previousPoint = points.getValue(previous)
                    val incoming = project(currentPoint, sectionAxis).let { now ->
                        val before = project(previousPoint, sectionAxis)
                        Point2(now.x - before.x, now.y - before.y)
                    }
                    candidates.maxByOrNull { candidate ->
                        val candidatePoint = project(points.getValue(candidate), sectionAxis)
                        val outgoingX = candidatePoint.x - project(currentPoint, sectionAxis).x
                        val outgoingY = candidatePoint.y - project(currentPoint, sectionAxis).y
                        val inLength = kotlin.math.sqrt(incoming.x * incoming.x + incoming.y * incoming.y).coerceAtLeast(EPSILON)
                        val outLength = kotlin.math.sqrt(outgoingX * outgoingX + outgoingY * outgoingY).coerceAtLeast(EPSILON)
                        (incoming.x * outgoingX + incoming.y * outgoingY) / (inLength * outLength)
                    } ?: break
                }
                previous = current
                current = next
                steps++
            }
            if (!closed || ordered.size < 3) continue
            val polygon = ordered.map { project(it, sectionAxis) }
            if (abs(signedArea(polygon)) > EPSILON) loops.add(polygon)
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
            if (levels.isEmpty() || abs(value - levels.last()) > EPSILON) levels.add(value)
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
            if (y1 - y0 <= EPSILON) continue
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
                if (max(rx0 - lx0, rx1 - lx1) <= EPSILON) continue
                // Two triangles form a scanline trapezoid. The even-odd pairing
                // naturally leaves nested holes unfilled.
                if (!emit(lx0, y0) || !emit(rx0, y0) || !emit(rx1, y1) ||
                    !emit(lx0, y0) || !emit(rx1, y1) || !emit(lx1, y1)) return FloatArray(0)
            }
        }
        return output.toFloatArray()
    }
}
