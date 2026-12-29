package io.emansec.hex.asr

object TinyAsrNative {
    private var loaded = false

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary("tinyasr_jni")
            loaded = true
            true
        } catch (t: Throwable) {
            false
        }
    }

    @JvmStatic
    external fun nativeVersion(): Int

    @JvmStatic
    external fun nativeInit(
        asrPath: String,
        vadPath: String,
        paraPath: String?,
        lidPath: String?
    ): Long

    @JvmStatic
    external fun nativeLoadLid(
        handle: Long,
        lidPath: String,
        vadPath: String
    ): Boolean

    @JvmStatic
    external fun nativeReleaseLid(handle: Long)

    @JvmStatic
    external fun nativePurgeHeap()

    @JvmStatic
    external fun nativeRelease(handle: Long)

    @JvmStatic
    external fun nativeSupportedLanguages(handle: Long): String

    @JvmStatic
    external fun nativeDetectLanguage(
        handle: Long,
        pcm: FloatArray,
        length: Int,
        candidates: String
    ): String

    @JvmStatic
    external fun nativeSessionNew(
        handle: Long,
        lang: String,
        beam: Int,
        lowCpu: Boolean
    ): Long

    @JvmStatic
    external fun nativeSessionPush(
        sessionHandle: Long,
        pcm: FloatArray,
        length: Int
    ): String

    @JvmStatic
    external fun nativeSessionFinish(sessionHandle: Long): String

    @JvmStatic
    external fun nativeSessionSetContext(
        sessionHandle: Long,
        title: String?,
        description: String?,
        caption: String?,
        score: Float
    )

    @JvmStatic
    external fun nativeSessionFree(sessionHandle: Long)
}
