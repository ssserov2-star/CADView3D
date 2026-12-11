package com.cadview3d.app

class NativeCoreBridge {
    external fun version(): String
    external fun loadStep(absolutePath: String): FloatArray
    external fun loadStepComponents(absolutePath: String): Array<FloatArray>?
    external fun loadStepXcafComponents(absolutePath: String): Array<StepNativeComponent>?

    companion object {
        init { System.loadLibrary("cadview") }
    }
}
