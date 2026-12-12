package com.cadview3d.app

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Orthonormal plane coordinates, in scene space. Presets retain their original
 * in-plane coordinate convention so the accepted X/Y/Z hatches do not rotate. */
internal data class PlaneVector(val x: Float, val y: Float, val z: Float) {
    fun dot(x: Float, y: Float, z: Float): Float = this.x*x + this.y*y + this.z*z
    fun cross(b: PlaneVector) = PlaneVector(y*b.z-z*b.y, z*b.x-x*b.z, x*b.y-y*b.x)
    fun normalized(): PlaneVector {
        val len = sqrt(x*x+y*y+z*z).coerceAtLeast(1e-8f)
        return PlaneVector(x/len,y/len,z/len)
    }
}
internal data class SectionPlane(val normal: PlaneVector, val u: PlaneVector, val v: PlaneVector) {
    fun point(uValue: Float, vValue: Float, position: Float): FloatArray = floatArrayOf(
        normal.x*position + u.x*uValue + v.x*vValue,
        normal.y*position + u.y*uValue + v.y*vValue,
        normal.z*position + u.z*uValue + v.z*vValue
    )
    companion object {
        private val X = PlaneVector(1f,0f,0f)
        private val Y = PlaneVector(0f,1f,0f)
        private val Z = PlaneVector(0f,0f,1f)
        fun from(axis: Int, azimuth: Float, elevation: Float): SectionPlane = when(axis) {
            0 -> SectionPlane(X,Y,Z)
            1 -> SectionPlane(Y,X,Z)
            2 -> SectionPlane(Z,X,Y)
            else -> {
                val a = (azimuth.coerceIn(-180f,180f) * Math.PI / 180).toFloat()
                val e = (elevation.coerceIn(-90f,90f) * Math.PI / 180).toFloat()
                val n = PlaneVector(cos(e)*cos(a),cos(e)*sin(a),sin(e)).normalized()
                // Longitude tangent remains well-defined at the poles.
                val u = PlaneVector(-sin(a),cos(a),0f).normalized()
                SectionPlane(n,u,n.cross(u).normalized())
            }
        }
    }
}
