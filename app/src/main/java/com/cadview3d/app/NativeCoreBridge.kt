package com.cadview3d.app

class NativeCoreBridge {
    external fun version(): String
    external fun loadStep(absolutePath: String): FloatArray
    external fun loadStepComponents(absolutePath: String): Array<FloatArray>?
    external fun loadStepXcafModel(absolutePath: String): StepNativeModel?
    external fun releaseStepModel(sessionId: Long)
    /** Located B-Rep bounds [minX,minY,minZ,maxX,maxY,maxZ] in original model coordinates. -1 = assembly. */
    external fun stepBounds(sessionId: Long, componentIndex: Int): DoubleArray?

    companion object {
        init { System.loadLibrary("cadview") }
    }
}
