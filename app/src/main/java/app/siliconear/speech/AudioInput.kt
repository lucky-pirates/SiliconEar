package app.siliconear.speech

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Audio source for transcription: 16 kHz mono PCM16 in 100 ms frames, on its own thread.
 * [Mic] records from the microphone, [Stream] reads audio sent by the calling app (EXTRA_AUDIO_SOURCE).
 */
abstract class AudioInput {
    companion object {
        const val RATE = 16_000
        const val FRAME = RATE / 10
    }

    interface Sink {
        /** Next audio frame (source thread). Returning false = the source should stop. */
        fun onFrame(pcm: ShortArray): Boolean
        /** The source ended; [error] = SpeechRecognizer.ERROR_* code, null = end of audio or [stop]. */
        fun onEnd(error: Int?, message: String?)
    }

    @Volatile protected var running = false
    private var thread: Thread? = null

    fun start(sink: Sink) {
        running = true
        thread = Thread({
            val result = runCatching { loop(sink) }
            running = false
            result.fold({ sink.onEnd(null, null) }, { sink.onEnd(android.speech.SpeechRecognizer.ERROR_AUDIO, it.message) })
        }, "siliconear-audio").also { it.start() }
    }

    fun stop() { running = false }

    protected abstract fun loop(sink: Sink)

    /** Microphone. [context] carries the calling app's AttributionSource (the mic indicator shows that app). */
    class Mic(private val context: Context, private val choice: Microphones.Choice) : AudioInput() {
        @SuppressLint("MissingPermission") // the service checks the permission before starting
        override fun loop(sink: Sink) {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val source = if (choice.bluetooth) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val record = AudioRecord.Builder()
                .setContext(context)
                .setAudioSource(source)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, FRAME * 2 * 4))
                .build()
            try {
                check(record.state == AudioRecord.STATE_INITIALIZED) { "microphone can't be opened" }
                choice.device?.let { record.setPreferredDevice(it) }
                record.startRecording()
                val frame = ShortArray(FRAME)
                while (running) {
                    var read = 0
                    while (read < FRAME && running) {
                        val n = record.read(frame, read, FRAME - read)
                        if (n < 0) error("reading from the microphone failed ($n)")
                        if (n == 0) break
                        read += n
                    }
                    if (read <= 0) break
                    if (!sink.onFrame(if (read == FRAME) frame.copyOf() else frame.copyOf(read))) break
                }
            } finally {
                runCatching { record.stop() }
                record.release()
            }
        }
    }

    /**
     * Audio from the calling app through a pipe, until it is closed. PCM16 or float, any channel count
     * and sample rate; converted to 16 kHz mono.
     */
    class Stream(
        private val pfd: ParcelFileDescriptor,
        private val encoding: Int,
        private val channels: Int,
        private val rate: Int,
    ) : AudioInput() {
        private companion object {
            const val POLL_MS = 200
            const val IDLE_MS = 30_000L
        }

        init {
            require(encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT) { "unsupported audio encoding $encoding" }
            require(channels in 1..8 && rate in 8_000..192_000) { "unsupported audio format ($channels channels, $rate Hz)" }
        }

        override fun loop(sink: Sink) {
            val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            val frameBytes = bytesPerSample * channels
            val resampler = Resampler(rate, RATE)
            val out = ShortArray(FRAME)
            var outSize = 0
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                val buf = ByteArray(frameBytes * (rate / 50).coerceAtLeast(1))
                val mono = FloatArray(buf.size / frameBytes)
                while (running) {
                    val n = readSome(input, buf, frameBytes)
                    if (n <= 0) break
                    val frames = n / frameBytes
                    val bb = ByteBuffer.wrap(buf, 0, n).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until frames) {
                        var sum = 0f
                        repeat(channels) { sum += if (bytesPerSample == 4) bb.getFloat() else bb.getShort() / 32768f }
                        mono[i] = sum / channels
                    }
                    resampler.process(mono, frames) { s ->
                        out[outSize++] = (s * 32767f).coerceIn(-32768f, 32767f).toInt().toShort()
                        if (outSize == FRAME) {
                            if (!sink.onFrame(out.copyOf())) running = false
                            outSize = 0
                        }
                    }
                }
            }
            if (outSize > 0 && running) sink.onFrame(out.copyOf(outSize))
        }

        /**
         * Waits until the pipe has data, checking [running] every [POLL_MS]. A plain blocking read would keep
         * the thread, the pipe and the session buffers alive after a cancel for as long as the caller keeps
         * its end open. No data for [IDLE_MS] ends the session.
         */
        private fun awaitData(): Boolean {
            val fd = StructPollfd().apply { fd = pfd.fileDescriptor; events = OsConstants.POLLIN.toShort() }
            var idle = 0L
            while (running) {
                if (Os.poll(arrayOf(fd), POLL_MS) > 0) return true
                idle += POLL_MS
                if (idle >= IDLE_MS) throw java.io.IOException("no audio from the app for ${IDLE_MS / 1000} s")
            }
            return false
        }

        /** Reads at least one whole frame (or nothing at the end of the pipe or after [stop]). */
        private fun readSome(input: InputStream, buf: ByteArray, frameBytes: Int): Int {
            if (!awaitData()) return -1
            var n = input.read(buf)
            if (n <= 0) return -1
            while (n % frameBytes != 0) {
                if (!awaitData()) return -1
                val m = input.read(buf, n, frameBytes - n % frameBytes)
                if (m <= 0) throw EOFException("pipe ended in the middle of a sample")
                n += m
            }
            return n
        }
    }
}

/** Linear resampling in chunks (good enough for speech recognition). No Android dependency. */
class Resampler(private val from: Int, private val to: Int) {
    init { require(from > 0 && to > 0) { "invalid sample rate $from → $to Hz" } }

    private val step = from.toDouble() / to
    /** Position of the next output; index 0 = last sample of the previous chunk ([prev]), 1.. = the new chunk. */
    private var t = 0.0
    private var prev = Float.NaN

    fun process(input: FloatArray, count: Int, emit: (Float) -> Unit) {
        if (count <= 0) return
        if (from == to) { for (i in 0 until count) emit(input[i]); return }
        if (prev.isNaN()) { prev = input[0]; t = 1.0 } // first output = first sample
        fun y(k: Int) = if (k == 0) prev else input[k - 1]
        while (t < count) {
            val k = t.toInt()
            val a = y(k)
            emit(a + (y(k + 1) - a) * (t - k).toFloat())
            t += step
        }
        t -= count
        prev = input[count - 1]
    }
}
