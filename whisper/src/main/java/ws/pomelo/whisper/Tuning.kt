package ws.pomelo.whisper

/** Speed settings for whisper.cpp, chosen with WhisperBenchmark (androidTest) on a real phone. */
internal object Tuning {

    /** Encoder frames per second of audio (whisper: 100 mel frames/s, halved by the conv stride). */
    private const val FRAMES_PER_SECOND = 50
    private const val FULL_WINDOW = 1500 // 30 s

    /**
     * Window = SCALE x the audio length, at least MIN_FRAMES. Measured with the tiny model: tighter
     * windows (length + 2.5..10 s, or min 384) garbled words or looped; this kept them right while
     * cutting the time 1.5x (11 s clip) to 3x (4 s clip).
     */
    const val SCALE = 2
    const val MIN_FRAMES = 768 // 15 s: audio from 15 s up uses the full window anyway

    /** 0 = whisper's default thread count (min(cores, 4)). */
    const val THREADS = 0

    /**
     * Whisper always encodes a 30 s window, so a 5 s note costs as much as a 30 s one. For short
     * audio, shrink the window. Returns 0 (full window) when that wouldn't save anything.
     */
    fun audioCtx(samples: Int, scale: Int = SCALE, min: Int = MIN_FRAMES): Int {
        val frames = samples.toLong() * FRAMES_PER_SECOND / AudioDecoder.SAMPLE_RATE
        val ctx = ((frames * scale).coerceAtLeast(min.toLong()) + 63) / 64 * 64 // multiple of 64
        return if (ctx >= FULL_WINDOW) 0 else ctx.toInt()
    }
}
