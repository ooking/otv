#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "_cgo_export.h"

JNIEXPORT jbyteArray JNICALL Java_com_xiaomitv_dtmb_MihomoService_invoke(
        JNIEnv *env, jclass cls, jbyteArray profile, jbyteArray name, jboolean probe) {
    jbyte *p = (*env)->GetByteArrayElements(env, profile, NULL);
    if (!p) return NULL;
    jbyte *n = name ? (*env)->GetByteArrayElements(env, name, NULL) : NULL;
    char *result = OTV((char *)p, (*env)->GetArrayLength(env, profile),
                       (char *)n, n ? (*env)->GetArrayLength(env, name) : 0, probe);
    if (n) (*env)->ReleaseByteArrayElements(env, name, n, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, profile, p, JNI_ABORT);
    if (!result) return NULL;
    jsize len = strlen(result);
    jbyteArray out = (*env)->NewByteArray(env, len);
    if (out) (*env)->SetByteArrayRegion(env, out, 0, len, (jbyte*)result);
    free(result);
    return out;
}

JNIEXPORT void JNICALL Java_com_xiaomitv_dtmb_MihomoService_shutdown(JNIEnv *env, jclass cls) {
    StopOTV();
}
