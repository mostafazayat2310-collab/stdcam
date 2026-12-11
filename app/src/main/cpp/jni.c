#include <jni.h>
#include <stdint.h>
#include "rnnoise.h"

JNIEXPORT jlong JNICALL
Java_com_studiocam_Rnnoise_create(JNIEnv *env, jclass cls) {
    return (jlong)(intptr_t) rnnoise_create(NULL);
}

JNIEXPORT jfloat JNICALL
Java_com_studiocam_Rnnoise_process(JNIEnv *env, jclass cls, jlong st, jfloatArray in, jfloatArray out) {
    jfloat *pi = (*env)->GetFloatArrayElements(env, in, NULL);
    jfloat *po = (*env)->GetFloatArrayElements(env, out, NULL);
    float vad = rnnoise_process_frame((DenoiseState *)(intptr_t) st, po, pi);
    (*env)->ReleaseFloatArrayElements(env, in, pi, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, out, po, 0);
    return vad;
}

JNIEXPORT void JNICALL
Java_com_studiocam_Rnnoise_destroy(JNIEnv *env, jclass cls, jlong st) {
    if (st != 0) rnnoise_destroy((DenoiseState *)(intptr_t) st);
}
