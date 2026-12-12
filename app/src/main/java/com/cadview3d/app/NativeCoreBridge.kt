package com.cadview3d.app

class NativeCoreBridge {
    external fun version(): String
    external fun loadStep(absolutePath: String): FloatArray
    external fun loadStepComponents(absolutePath: String): Array<FloatArray>?
    external fun loadStepXcafModel(absolutePath: String): StepNativeModel?
    external fun releaseStepModel(sessionId: Long)
    /** Located B-Rep bounds [minX,minY,minZ,maxX,maxY,maxZ] in original model coordinates. -1 = assembly. */
    external fun stepBounds(sessionId: Long, componentIndex: Int): DoubleArray?
    /** Cap triangles and contour lines in scene coordinates; null means use mesh fallback. */
    external fun stepSection(sessionId: Long, componentIndex: Int,
        nx: Double, ny: Double, nz: Double, position: Double, units: Double,
        ox: Double, oy: Double, oz: Double, sx: Double, sy: Double, sz: Double): Array<FloatArray>?

    /** Original STEP coordinates: header + 12-double analytic feature records. */
    external fun stepFeatures(sessionId: Long, componentIndex: Int): DoubleArray?

    /** Conservative full-cylinder hole groups, original STEP coordinates. */
    external fun stepHoles(sessionId: Long, componentIndex: Int): DoubleArray?

    /** 0 = no original cylindrical face in the visible ray interval. */
    external fun stepPickCylinder(sessionId: Long, componentIndex: Int, origin: DoubleArray,
        direction: DoubleArray, lower: Double, upper: Double): Int

    companion object {
        init { System.loadLibrary("cadview") }
    }
}
