package ws.pomelo.whisper

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

internal class AudioTooLongException(message: String) : IOException(message)

/** The first [size] entries of [samples] are the audio (spare capacity is not copied away). */
internal class Samples(val samples: FloatArray, val size: Int)

/**
 * Decodes any audio Android can play (the recorder's AAC/M4A included) into what whisper.cpp
 * takes: 16 kHz mono float samples.
 */
internal object AudioDecoder {

    const val SAMPLE_RATE = 16_000
    private const val TIMEOUT_US = 10_000L

    fun decode(context: Context, uri: Uri, maxDurationMs: Long, cancelled: AtomicBoolean): Samples {
        val maxSamples = maxDurationMs * SAMPLE_RATE / 1000
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            if (durationUs / 1000 > maxDurationMs) {
                throw AudioTooLongException("Recording longer than ${maxDurationMs / 60_000} min")
            }

            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            val output = SampleBuffer(initialCapacity = (durationUs * SAMPLE_RATE / 1_000_000).toInt() + SAMPLE_RATE, maxSamples)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            var resampler = Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), SAMPLE_RATE, output::add)

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (cancelled.get()) throw IOException("Cancelled")
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val index = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFormat = decoder.outputFormat
                    channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floatPcm = outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    resampler.flush()
                    resampler = Resampler(outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE), SAMPLE_RATE, output::add)
                } else if (index >= 0) {
                    val buffer = decoder.getOutputBuffer(index)!!
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    pushMono(buffer.order(ByteOrder.LITTLE_ENDIAN), channels, floatPcm, resampler)
                    decoder.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
            resampler.flush()
            if (output.size == 0) throw IOException("Recording has no audio")
            return output.toSamples()
        } catch (e: IllegalStateException) {
            throw IOException("Decoder error: ${e.message}", e)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            codec?.release()
            extractor.release()
        }
    }

    /** Downmixes interleaved frames to mono and feeds the resampler. */
    private fun pushMono(buffer: ByteBuffer, channels: Int, floatPcm: Boolean, resampler: Resampler) {
        if (floatPcm) {
            val samples = buffer.asFloatBuffer()
            while (samples.remaining() >= channels) {
                var sum = 0f
                repeat(channels) { sum += samples.get() }
                resampler.push(sum / channels)
            }
        } else {
            val samples = buffer.asShortBuffer()
            while (samples.remaining() >= channels) {
                var sum = 0f
                repeat(channels) { sum += samples.get() / 32768f }
                resampler.push(sum / channels)
            }
        }
    }

    /**
     * Streaming sample-rate converter. Downsampling averages the input samples that fall into
     * each output sample (a box filter, enough for speech); upsampling repeats samples.
     */
    private class Resampler(private val inRate: Int, private val outRate: Int, private val emit: (Float) -> Unit) {
        private var inIndex = 0L
        private var outIndex = 0L
        private var sum = 0.0
        private var count = 0

        fun push(sample: Float) {
            val target = inIndex * outRate / inRate
            if (target != outIndex) {
                val value = if (count > 0) (sum / count).toFloat() else sample
                while (outIndex < target) {
                    emit(value)
                    outIndex++
                }
                sum = 0.0
                count = 0
            }
            sum += sample
            count++
            inIndex++
        }

        fun flush() {
            if (count > 0) emit((sum / count).toFloat())
            sum = 0.0
            count = 0
        }
    }

    /** Growable float array with a hard cap. */
    private class SampleBuffer(initialCapacity: Int, private val maxSamples: Long) {
        private var data = FloatArray(initialCapacity.coerceIn(SAMPLE_RATE, maxSamples.toInt()))
        var size = 0
            private set

        fun add(sample: Float) {
            if (size == data.size) {
                if (size >= maxSamples) throw AudioTooLongException("Recording too long")
                data = data.copyOf(minOf(size.toLong() * 3 / 2, maxSamples).toInt())
            }
            data[size++] = sample
        }

        fun toSamples() = Samples(data, size)
    }
}
