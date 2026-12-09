#include <jni.h>

extern "C"
JNIEXPORT jstring JNICALL
Java_com_cadview3d_app_NativeCoreBridge_version(JNIEnv *env, jobject) {
    return env->NewStringUTF("CADView native bootstrap 0.1.0");
}
