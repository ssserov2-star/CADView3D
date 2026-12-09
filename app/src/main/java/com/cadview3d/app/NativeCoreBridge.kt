package com.cadview3d.app

class NativeCoreBridge {
    external fun version(): String
    companion object { init { System.loadLibrary("cadview") } }
}
