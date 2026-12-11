#include <jni.h>
#include <stdlib.h>
#include <string.h>

// Configure the libc namespace that the embedded Rust library will use.
// Under Android's native bridge ART and guest native code can see different
// environments. All calls happen before the first Rust worker is started.
JNIEXPORT jboolean JNICALL Java_com_alky_aide_CodexService_setRuntimeVariable(
        JNIEnv *env, jobject service, jstring name, jbyteArray bytes) {
    (void)service;
    const char *key = (*env)->GetStringUTFChars(env, name, NULL);
    if (!key) return JNI_FALSE;
    jsize size = (*env)->GetArrayLength(env, bytes);
    char *value = calloc((size_t)size + 1, 1);
    jboolean ok = JNI_FALSE;
    if (value) {
        (*env)->GetByteArrayRegion(env, bytes, 0, size, (jbyte *)value);
        if (!(*env)->ExceptionCheck(env) && !memchr(value, 0, size))
            ok = setenv(key, value, 1) == 0;
        for (volatile char *p = value; p < value + size; ++p) *p = 0;
        free(value);
    }
    (*env)->ReleaseStringUTFChars(env, name, key);
    return ok;
}
