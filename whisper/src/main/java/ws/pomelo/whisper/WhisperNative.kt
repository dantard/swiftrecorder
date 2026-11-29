package ws.pomelo.whisper

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** whisper.cpp through JNI (src/main/cpp). Only used inside WhisperService's process. */
internal object WhisperNative {
    init {
        System.loadLibrary("whisper_jni")
    }

    @JvmStatic
    @Throws(IOException::class)
    external fun loadModel(modelPath: String): Long

    @JvmStatic
    external fun releaseModel(handle: Long)

    /** First [count] of [samples]: 16 kHz mono in [-1, 1]. [language] null = auto-detect. Returns UTF-8 text. */
    @JvmStatic
    @Throws(IOException::class)
    external fun transcribe(
        handle: Long, samples: FloatArray, count: Int, language: String?, cancelled: AtomicBoolean
    ): ByteArray
}
