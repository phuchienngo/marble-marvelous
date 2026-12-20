#include <android/asset_manager_jni.h>
#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>

#include "xz.h"

struct xz_asset_stream {
    AAsset *asset;
    jobject assets;
    struct xz_dec *decoder;
    struct xz_buf buffers;
    uint8_t input[32768];
    bool input_finished;
    bool finished;
};

static void throw_io(JNIEnv *env, const char *message) {
    jclass type = (*env)->FindClass(env, "java/io/IOException");
    if (type != NULL) {
        (*env)->ThrowNew(env, type, message);
    }
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    xz_crc32_init();
    xz_crc64_init();
    return JNI_VERSION_1_6;
}

JNIEXPORT jlong JNICALL
Java_com_phuchienngo_marblemarvelous_filament_FilamentXzAssetStream_openNative(
        JNIEnv *env, jobject self, jobject assets, jstring path) {
    (void)self;
    AAssetManager *manager = AAssetManager_fromJava(env, assets);
    if (manager == NULL) {
        if (!(*env)->ExceptionCheck(env)) {
            throw_io(env, "Could not access bundled assets");
        }
        return 0;
    }
    const char *name = (*env)->GetStringUTFChars(env, path, NULL);
    if (name == NULL) {
        return 0;
    }
    AAsset *asset = AAssetManager_open(manager, name, AASSET_MODE_STREAMING);
    (*env)->ReleaseStringUTFChars(env, path, name);
    if (asset == NULL) {
        throw_io(env, "Could not open bundled XZ asset");
        return 0;
    }

    struct xz_asset_stream *stream = calloc(1, sizeof(*stream));
    if (stream != NULL) {
        stream->decoder = xz_dec_init(XZ_DYNALLOC, 2 * 1024 * 1024);
        if (stream->decoder != NULL) {
            stream->assets = (*env)->NewGlobalRef(env, assets);
            if (stream->assets != NULL) {
                stream->asset = asset;
                stream->buffers.in = stream->input;
                return (jlong)(intptr_t)stream;
            }
            xz_dec_end(stream->decoder);
        }
        free(stream);
    }
    AAsset_close(asset);
    if (!(*env)->ExceptionCheck(env)) {
        throw_io(env, "Could not allocate XZ decoder");
    }
    return 0;
}

static jint read_asset(JNIEnv *env, struct xz_asset_stream *stream, uint8_t *output, size_t count) {
    if (stream->finished) {
        return -1;
    }

    struct xz_buf *buffers = &stream->buffers;
    buffers->out = output;
    buffers->out_pos = 0;
    buffers->out_size = count;
    while (buffers->out_pos < buffers->out_size && !stream->finished) {
        if (buffers->in_pos == buffers->in_size && !stream->input_finished) {
            int available = AAsset_read(stream->asset, stream->input, sizeof(stream->input));
            if (available < 0) {
                throw_io(env, "Could not read bundled XZ asset");
                return -1;
            }
            buffers->in_pos = 0;
            buffers->in_size = (size_t)available;
            stream->input_finished = available == 0;
        }
        enum xz_ret result = xz_dec_catrun(stream->decoder, buffers, stream->input_finished);
        if (result == XZ_STREAM_END) {
            stream->finished = true;
        } else if (result != XZ_OK) {
            throw_io(env, "Invalid XZ asset");
            return -1;
        }
    }
    return buffers->out_pos == 0 ? -1 : (jint)buffers->out_pos;
}

JNIEXPORT jint JNICALL
Java_com_phuchienngo_marblemarvelous_filament_FilamentXzAssetStream_readNative(
        JNIEnv *env, jobject self, jlong handle, jbyteArray bytes, jint offset, jint count) {
    (void)self;
    struct xz_asset_stream *stream = (struct xz_asset_stream *)(intptr_t)handle;
    uint8_t output[8192];
    size_t limit = (size_t)count < sizeof(output) ? (size_t)count : sizeof(output);
    jint size = read_asset(env, stream, output, limit);
    if (size > 0) {
        (*env)->SetByteArrayRegion(env, bytes, offset, size, (const jbyte *)output);
    }
    return size;
}

JNIEXPORT jint JNICALL
Java_com_phuchienngo_marblemarvelous_filament_FilamentXzAssetStream_readDirectNative(
        JNIEnv *env, jobject self, jlong handle, jobject buffer, jint offset, jint count) {
    (void)self;
    struct xz_asset_stream *stream = (struct xz_asset_stream *)(intptr_t)handle;
    uint8_t *output = (*env)->GetDirectBufferAddress(env, buffer);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, buffer);
    if (output == NULL || offset < 0 || count < 0 || (jlong)offset + count > capacity) {
        throw_io(env, "Invalid direct XZ output buffer");
        return -1;
    }
    return read_asset(env, stream, output + offset, (size_t)count);
}

JNIEXPORT void JNICALL
Java_com_phuchienngo_marblemarvelous_filament_FilamentXzAssetStream_closeNative(
        JNIEnv *env, jobject self, jlong handle) {
    (void)self;
    struct xz_asset_stream *stream = (struct xz_asset_stream *)(intptr_t)handle;
    xz_dec_end(stream->decoder);
    AAsset_close(stream->asset);
    (*env)->DeleteGlobalRef(env, stream->assets);
    free(stream);
}
