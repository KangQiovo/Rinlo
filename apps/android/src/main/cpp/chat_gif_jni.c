#include "chat_gif_optimizer.h"
#include <jni.h>
#include <stdlib.h>

JNIEXPORT jboolean JNICALL
Java_io_github_kangqiovo_rinlo_ChatGifOptimizer_optimizeFileDescriptors(
    JNIEnv *env, jobject instance, jint input_fd, jint output_fd, jlong max_output_bytes) {
    (void)env;
    (void)instance;
    return max_output_bytes > 0 && rinlo_gif_optimize(input_fd, output_fd, (uint64_t)max_output_bytes)
        ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_kangqiovo_rinlo_ChatGifOptimizer_editAnimation(
    JNIEnv *env, jobject instance, jbyteArray source, jint capacity, jfloatArray bounds,
    jint turns, jboolean mirrored, jfloatArray matrix) {
    (void)instance;
    if (!source || !bounds || capacity < 14 || capacity > 5 * 1024 * 1024 ||
        (*env)->GetArrayLength(env, bounds) != 4 ||
        (matrix && (*env)->GetArrayLength(env, matrix) != 20)) return NULL;
    const jsize length = (*env)->GetArrayLength(env, source);
    if (length < 14 || length > 5 * 1024 * 1024) return NULL;
    jfloat rect[4], colors[20];
    (*env)->GetFloatArrayRegion(env, bounds, 0, 4, rect);
    if (matrix) (*env)->GetFloatArrayRegion(env, matrix, 0, 20, colors);
    if ((*env)->ExceptionCheck(env)) return NULL;
    uint8_t *out = malloc((size_t)capacity);
    if (out == NULL) return NULL;
    jbyteArray result = NULL;
    jbyte *bytes = (*env)->GetByteArrayElements(env, source, NULL);
    if (bytes) {
        const size_t count = rinlo_gif_edit((const uint8_t *)bytes, (size_t)length, out, (size_t)capacity,
                                             rect, turns, mirrored, matrix ? colors : NULL);
        (*env)->ReleaseByteArrayElements(env, source, bytes, JNI_ABORT);
        if (count) {
            result = (*env)->NewByteArray(env, (jsize)count);
            if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)count, (const jbyte *)out);
        }
    }
    free(out);
    return result;
}
