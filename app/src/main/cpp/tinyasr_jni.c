#define _GNU_SOURCE
#include <jni.h>
#include <android/log.h>
#include <malloc.h>
#include <sched.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "tinyasr.h"
#include "tinylid.h"

#define LOG_TAG "HexTinyASR"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static void purge_native_heap(void) {
#ifdef M_PURGE_ALL
    if (mallopt(M_PURGE_ALL, 0) != 0) {
        return;
    }
#endif
#ifdef M_PURGE
    mallopt(M_PURGE, 0);
#endif
}

typedef struct {
    tinyasr_models *asr;
    TinylidModel *lid;
    int threads;
} HexAsrContext;

static double monotonic_clock_sec(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        return 0.0;
    }
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max_cap = 0;
    for (; n < CPU_SETSIZE && n < 32; n++) {
        char path[96];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) {
            cap[n] = 0;
        }
        fclose(f);
        if (cap[n] > max_cap) {
            max_cap = cap[n];
        }
    }
    if (max_cap <= 0 || n <= 0) {
        return 2;
    }

    cpu_set_t set;
    CPU_ZERO(&set);
    int selected = 0;

    // Prefer prime cores (>= 88% capacity) when at least 2 exist; otherwise include big cores (>= 60%)
    for (int i = 0; i < n; i++) {
        if (cap[i] * 100 >= max_cap * 88) {
            CPU_SET(i, &set);
            selected++;
        }
    }
    if (selected < 2) {
        CPU_ZERO(&set);
        selected = 0;
        for (int i = 0; i < n; i++) {
            if (cap[i] * 100 >= max_cap * 60) {
                CPU_SET(i, &set);
                selected++;
            }
        }
    }

    if (selected > 0) {
        if (sched_setaffinity(0, sizeof(set), &set) != 0) {
            LOGI("sched_setaffinity unavailable, continuing with %d threads", selected);
        }
    }
    if (selected <= 0) return 2;
    if (selected > 4) return 4;
    return selected;
}

static uint8_t *read_entire_file(const char *path, size_t *out_len) {
    *out_len = 0;
    if (path == NULL || path[0] == '\0') return NULL;
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        return NULL;
    }
    long sz = ftell(f);
    if (sz <= 0) {
        fclose(f);
        return NULL;
    }
    rewind(f);
    uint8_t *buf = (uint8_t *)malloc((size_t)sz);
    if (!buf) {
        fclose(f);
        return NULL;
    }
    size_t rd = fread(buf, 1, (size_t)sz, f);
    fclose(f);
    if (rd != (size_t)sz) {
        free(buf);
        return NULL;
    }
    *out_len = rd;
    return buf;
}

JNIEXPORT jint JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeVersion(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jlong JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeInit(
    JNIEnv *env,
    jclass clazz,
    jstring j_asr_path,
    jstring j_vad_path,
    jstring j_para_path,
    jstring j_lid_path
) {
    (void)clazz;
    if (!j_asr_path || !j_vad_path) return 0;

    const char *asr_path = (*env)->GetStringUTFChars(env, j_asr_path, NULL);
    const char *vad_path = (*env)->GetStringUTFChars(env, j_vad_path, NULL);
    const char *para_path = j_para_path ? (*env)->GetStringUTFChars(env, j_para_path, NULL) : NULL;
    const char *lid_path = j_lid_path ? (*env)->GetStringUTFChars(env, j_lid_path, NULL) : NULL;

    double t_start = monotonic_clock_sec();
    int big_threads = pin_to_big_cores();
    char err[512];
    memset(err, 0, sizeof(err));

    tinyasr_models *asr = tinyasr_load_file(asr_path, vad_path, err, sizeof(err));
    if (!asr) {
        LOGE("tinyasr_load_file failed: %s", err);
        (*env)->ReleaseStringUTFChars(env, j_asr_path, asr_path);
        (*env)->ReleaseStringUTFChars(env, j_vad_path, vad_path);
        if (para_path) (*env)->ReleaseStringUTFChars(env, j_para_path, para_path);
        if (lid_path) (*env)->ReleaseStringUTFChars(env, j_lid_path, lid_path);
        purge_native_heap();
        return 0;
    }

    if (para_path && para_path[0] != '\0') {
        char para_err[256];
        memset(para_err, 0, sizeof(para_err));
        if (!tinyasr_set_para_file(asr, para_path, para_err, sizeof(para_err))) {
            LOGE("tinyasr_set_para_file warning: %s", para_err);
        }
    }

    tinyasr_set_threads(asr, (uint32_t)big_threads);

    TinylidModel *lid = NULL;
    if (lid_path && lid_path[0] != '\0') {
        size_t lid_len = 0;
        uint8_t *lid_bytes = read_entire_file(lid_path, &lid_len);
        if (lid_bytes && lid_len > 0) {
            lid = tinylid_load(lid_bytes, lid_len);
            free(lid_bytes);
            if (lid) {
                size_t vad_len = 0;
                uint8_t *vad_bytes = read_entire_file(vad_path, &vad_len);
                if (vad_bytes && vad_len > 0) {
                    tinylid_set_vad(lid, vad_bytes, vad_len);
                    free(vad_bytes);
                }
                // Run LID on the caller's prime-core-pinned thread to avoid a duplicate worker pool
                tinylid_set_threads(lid, 1);
            } else {
                LOGE("tinylid_load returned NULL");
            }
        }
    }

    (*env)->ReleaseStringUTFChars(env, j_asr_path, asr_path);
    (*env)->ReleaseStringUTFChars(env, j_vad_path, vad_path);
    if (para_path) (*env)->ReleaseStringUTFChars(env, j_para_path, para_path);
    if (lid_path) (*env)->ReleaseStringUTFChars(env, j_lid_path, lid_path);

    HexAsrContext *ctx = (HexAsrContext *)calloc(1, sizeof(HexAsrContext));
    if (!ctx) {
        if (lid) tinylid_free(lid);
        tinyasr_free(asr);
        purge_native_heap();
        return 0;
    }
    ctx->asr = asr;
    ctx->lid = lid;
    ctx->threads = big_threads;

    // Immediately return temporary tensor/file parsing buffers back to Linux
    purge_native_heap();

    double elapsed_ms = (monotonic_clock_sec() - t_start) * 1000.0;
    LOGI("Initialized TinyASR v%u in %.1f ms with %d big-core threads (LID=%s)",
         tinyasr_version(), elapsed_ms, big_threads, lid ? "enabled" : "lazy-off");
    return (jlong)(intptr_t)ctx;
}

JNIEXPORT jboolean JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeLoadLid(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jstring j_lid_path,
    jstring j_vad_path
) {
    (void)clazz;
    HexAsrContext *ctx = (HexAsrContext *)(intptr_t)handle;
    if (!ctx || !j_lid_path || !j_vad_path) return JNI_FALSE;
    if (ctx->lid) return JNI_TRUE;

    double t_start = monotonic_clock_sec();
    const char *lid_path = (*env)->GetStringUTFChars(env, j_lid_path, NULL);
    const char *vad_path = (*env)->GetStringUTFChars(env, j_vad_path, NULL);

    TinylidModel *lid = NULL;
    size_t lid_len = 0;
    uint8_t *lid_bytes = read_entire_file(lid_path, &lid_len);
    if (lid_bytes && lid_len > 0) {
        lid = tinylid_load(lid_bytes, lid_len);
        free(lid_bytes);
        if (lid) {
            size_t vad_len = 0;
            uint8_t *vad_bytes = read_entire_file(vad_path, &vad_len);
            if (vad_bytes && vad_len > 0) {
                tinylid_set_vad(lid, vad_bytes, vad_len);
                free(vad_bytes);
            }
            tinylid_set_threads(lid, 1);
        }
    }

    (*env)->ReleaseStringUTFChars(env, j_lid_path, lid_path);
    (*env)->ReleaseStringUTFChars(env, j_vad_path, vad_path);
    purge_native_heap();

    if (!lid) return JNI_FALSE;
    ctx->lid = lid;
    LOGI("Loaded TinyLID lazily in %.1f ms", (monotonic_clock_sec() - t_start) * 1000.0);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeReleaseLid(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    HexAsrContext *ctx = (HexAsrContext *)(intptr_t)handle;
    if (!ctx || !ctx->lid) return;
    tinylid_free(ctx->lid);
    ctx->lid = NULL;
    purge_native_heap();
    LOGI("Released TinyLID after language detection and purged native heap");
}

JNIEXPORT void JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativePurgeHeap(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    purge_native_heap();
}

JNIEXPORT void JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeRelease(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    HexAsrContext *ctx = (HexAsrContext *)(intptr_t)handle;
    if (!ctx) return;
    if (ctx->lid) tinylid_free(ctx->lid);
    if (ctx->asr) tinyasr_free(ctx->asr);
    free(ctx);
    purge_native_heap();
    LOGI("Released TinyASR native context and purged heap for standby");
}

JNIEXPORT jstring JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeSupportedLanguages(JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    HexAsrContext *ctx = (HexAsrContext *)(intptr_t)handle;
    if (!ctx || !ctx->asr) return (*env)->NewStringUTF(env, "");
    uint32_t count = tinyasr_lang_count(ctx->asr);
    char buf[512];
    size_t pos = 0;
    buf[0] = '\0';
    for (uint32_t i = 0; i < count; i++) {
        const char *code = tinyasr_lang(ctx->asr, i);
        if (!code) continue;
        int written = snprintf(buf + pos, sizeof(buf) - pos, "%s%s", (pos > 0 ? "," : ""), code);
        if (written < 0 || (size_t)written >= sizeof(buf) - pos) break;
        pos += (size_t)written;
    }
    return (*env)->NewStringUTF(env, buf);
}

JNIEXPORT jstring JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeDetectLanguage(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jfloatArray j_pcm,
    jint length,
    jstring j_candidates
) {
    (void)clazz;
    HexAsrContext *ctx = (HexAsrContext *)(intptr_t)handle;
    if (!ctx || !ctx->lid || !j_pcm || length <= 0) {
        return (*env)->NewStringUTF(env, "");
    }

    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    size_t n = (size_t)(length < arr_len ? length : arr_len);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (!pcm) return (*env)->NewStringUTF(env, "");

    const char *candidates = j_candidates ? (*env)->GetStringUTFChars(env, j_candidates, NULL) : "pt,en";
    char lang_out[32];
    memset(lang_out, 0, sizeof(lang_out));
    float prob = 0.0f;

    int32_t rc = tinylid_detect(ctx->lid, pcm, n, candidates, lang_out, sizeof(lang_out), &prob);

    if (j_candidates && candidates) {
        (*env)->ReleaseStringUTFChars(env, j_candidates, candidates);
    }
    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);

    if (rc != 1 || lang_out[0] == '\0') {
        return (*env)->NewStringUTF(env, "");
    }

    char out[64];
    snprintf(out, sizeof(out), "%s:%.3f", lang_out, prob);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jlong JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeSessionNew(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jstring j_lang,
    jint beam,
    jboolean low_cpu
) {
    (void)clazz;
    HexAsrContext *ctx = (HexAsrContext *)(intptr_t)handle;
    if (!ctx || !ctx->asr || !j_lang) return 0;

    pin_to_big_cores();

    const char *lang = (*env)->GetStringUTFChars(env, j_lang, NULL);
    char err[256];
    memset(err, 0, sizeof(err));

    tinyasr_session *session = tinyasr_session_new(
        ctx->asr,
        lang,
        monotonic_clock_sec,
        (uint32_t)(beam >= 0 ? beam : 0),
        low_cpu ? 1 : 0,
        err,
        sizeof(err)
    );

    if (!session) {
        LOGE("tinyasr_session_new(%s) failed: %s", lang, err);
    }
    (*env)->ReleaseStringUTFChars(env, j_lang, lang);
    return (jlong)(intptr_t)session;
}

JNIEXPORT jstring JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeSessionPush(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle,
    jfloatArray j_pcm,
    jint length
) {
    (void)clazz;
    tinyasr_session *session = (tinyasr_session *)(intptr_t)session_handle;
    if (!session || !j_pcm || length <= 0) {
        return (*env)->NewStringUTF(env, "[]");
    }

    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    size_t n = (size_t)(length < arr_len ? length : arr_len);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (!pcm) return (*env)->NewStringUTF(env, "[]");

    const char *json = tinyasr_session_push(session, pcm, n);
    jstring result = (*env)->NewStringUTF(env, json ? json : "[]");

    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
    return result;
}

JNIEXPORT jstring JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeSessionFinish(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle
) {
    (void)clazz;
    tinyasr_session *session = (tinyasr_session *)(intptr_t)session_handle;
    if (!session) {
        return (*env)->NewStringUTF(env, "[]");
    }
    const char *json = tinyasr_session_finish(session);
    return (*env)->NewStringUTF(env, json ? json : "[]");
}

JNIEXPORT void JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeSessionSetContext(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle,
    jstring j_title,
    jstring j_description,
    jstring j_caption,
    jfloat score
) {
    (void)clazz;
    tinyasr_session *session = (tinyasr_session *)(intptr_t)session_handle;
    if (!session) return;

    const char *title = j_title ? (*env)->GetStringUTFChars(env, j_title, NULL) : NULL;
    const char *description = j_description ? (*env)->GetStringUTFChars(env, j_description, NULL) : NULL;
    const char *caption = j_caption ? (*env)->GetStringUTFChars(env, j_caption, NULL) : NULL;

    tinyasr_session_set_context(session, title, description, caption, score);

    size_t t_len = title ? strlen(title) : 0;
    size_t c_len = caption ? strlen(caption) : 0;
    size_t d_len = description ? strlen(description) : 0;
    if (t_len > 0 || c_len > 0 || d_len > 0) {
        LOGI("Applied vocabulary biasing (title=%zuB, caption=%zuB, desc=%zuB)", t_len, c_len, d_len);
    }

    if (j_title && title) (*env)->ReleaseStringUTFChars(env, j_title, title);
    if (j_description && description) (*env)->ReleaseStringUTFChars(env, j_description, description);
    if (j_caption && caption) (*env)->ReleaseStringUTFChars(env, j_caption, caption);
}

JNIEXPORT void JNICALL
Java_io_emansec_hex_asr_TinyAsrNative_nativeSessionFree(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle
) {
    (void)env;
    (void)clazz;
    tinyasr_session *session = (tinyasr_session *)(intptr_t)session_handle;
    if (session) {
        tinyasr_session_free(session);
        purge_native_heap();
    }
}
