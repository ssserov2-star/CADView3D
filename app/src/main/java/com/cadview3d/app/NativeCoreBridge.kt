package com.cadview3d.app

class NativeCoreBridge {
    external fun version(): String
    external fun loadStep(absolutePath: String): FloatArray

    companion object {
        init { System.loadLibrary("cadview") }
    }
}
