package ws.pomelo.whisper

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Measures whisper.cpp settings on a real device (downloads the model on first run):
 *   ./gradlew :whisper:connectedDebugAndroidTest
 *   adb logcat -s WhisperBench
 */
@RunWith(AndroidJUnit4::class)
class WhisperBenchmark {

    private class Clip(val asset: String, val language: String, val mustContain: String)

    private val clips = listOf(
        Clip("whisper-smoke.wav", "en", "ask not what your country can do for you"), // 11 s
        Clip("whisper-spanish.wav", "es", ""), // 4 s
    )

    private class Config(val name: String, val threads: Int, val autoLanguage: Boolean = false, val ctx: (Int) -> Int)

    private val configs = listOf(
        Config("full window", 4) { 0 },
        Config("full window, auto language", 4, autoLanguage = true) { 0 },
        Config("tuned window", 4) { Tuning.audioCtx(it) },
        Config("tuned window, auto language", 4, autoLanguage = true) { Tuning.audioCtx(it) },
    )

    @Test
    fun benchmark() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val model = ModelStore.ensure(context, WhisperModel.TINY, AtomicBoolean())
        val handle = WhisperNative.loadModel(model.path)
        val failures = mutableListOf<String>()
        try {
            for (clip in clips) {
                val file = File(context.cacheDir, clip.asset)
                testContext.assets.open(clip.asset).use { input -> file.outputStream().use { input.copyTo(it) } }
                val audio = AudioDecoder.decode(context, Uri.fromFile(file), 30 * 60_000L, AtomicBoolean())
                val seconds = audio.size / AudioDecoder.SAMPLE_RATE.toFloat()

                for (config in configs) {
                    val ctx = config.ctx(audio.size)
                    val language = clip.language.takeUnless { config.autoLanguage }
                    run(handle, audio, language, ctx, config.threads) // warm-up
                    val runs = (1..3).map { run(handle, audio, language, ctx, config.threads) }
                    val best = runs.minBy { it.first }
                    Log.i(TAG, "%s (%.1f s) | %-36s | ctx=%4d | total %5d ms | encode %5.0f | decode %4.0f | \"%s\"".format(
                        clip.asset, seconds, config.name, ctx, best.first, best.second[0],
                        best.second[1] + best.second[2] + best.second[3], best.third
                    ))
                    if (clip.mustContain.isNotEmpty()) {
                        val normalized = best.third.lowercase().replace(Regex("[^a-z ]"), "")
                        if (!normalized.contains(clip.mustContain)) failures += "${clip.asset} / ${config.name}"
                    }
                }
            }
        } finally {
            WhisperNative.releaseModel(handle)
        }
        Log.i(TAG, "Wrong transcripts: ${failures.ifEmpty { listOf("none") }}")
        assertTrue("Wrong transcripts: $failures", failures.isEmpty())
    }

    private fun run(handle: Long, audio: Samples, language: String?, ctx: Int, threads: Int): Triple<Long, FloatArray, String> {
        val start = SystemClock.elapsedRealtime()
        val text = String(
            WhisperNative.transcribe(handle, audio.samples, audio.size, language, ctx, threads, AtomicBoolean()),
            Charsets.UTF_8
        ).trim()
        return Triple(SystemClock.elapsedRealtime() - start, WhisperNative.lastTimings(handle), text)
    }

    companion object {
        private const val TAG = "WhisperBench"
    }
}
