package app.siliconear.speech

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Zdroj zvuku pre prepis: 16 kHz mono PCM16 po 100 ms úsekoch, na vlastnom vlákne.
 * [Mic] nahráva mikrofónom, [Stream] číta zvuk, ktorý poslala volajúca appka (EXTRA_AUDIO_SOURCE).
 */
abstract class AudioInput {
    companion object {
        const val RATE = 16_000
        const val FRAME = RATE / 10
    }

    interface Sink {
        /** Ďalší úsek zvuku (vlákno zdroja). Vráti false = zdroj má skončiť. */
        fun onFrame(pcm: ShortArray): Boolean
        /** Zdroj skončil; [error] = kód SpeechRecognizer.ERROR_*, null = koniec zvuku alebo [stop]. */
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

    /** Mikrofón. [context] nesie AttributionSource volajúcej appky (indikátor mikrofónu ukáže ju). */
    class Mic(private val context: Context, private val choice: Microphones.Choice) : AudioInput() {
        @SuppressLint("MissingPermission") // povolenie overí služba pred štartom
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
                check(record.state == AudioRecord.STATE_INITIALIZED) { "mikrofón sa nedá otvoriť" }
                choice.device?.let { record.setPreferredDevice(it) }
                record.startRecording()
                val frame = ShortArray(FRAME)
                while (running) {
                    var read = 0
                    while (read < FRAME && running) {
                        val n = record.read(frame, read, FRAME - read)
                        if (n < 0) error("čítanie z mikrofónu zlyhalo ($n)")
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
     * Zvuk od volajúcej appky cez rúru, až do jej zatvorenia. PCM16 alebo float, ľubovoľný počet
     * kanálov a vzorkovacia frekvencia; prevedie sa na 16 kHz mono.
     */
    class Stream(
        private val pfd: ParcelFileDescriptor,
        private val encoding: Int,
        private val channels: Int,
        private val rate: Int,
    ) : AudioInput() {
        init {
            require(encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT) { "nepodporované kódovanie zvuku $encoding" }
            require(channels in 1..8 && rate in 8_000..192_000) { "nepodporovaný formát zvuku ($channels kanálov, $rate Hz)" }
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

        /** Prečíta aspoň jeden celý rámec (alebo nič na konci rúry). */
        private fun readSome(input: InputStream, buf: ByteArray, frameBytes: Int): Int {
            var n = input.read(buf)
            if (n <= 0) return -1
            while (n % frameBytes != 0) {
                val m = input.read(buf, n, frameBytes - n % frameBytes)
                if (m <= 0) throw EOFException("rúra skončila uprostred vzorky")
                n += m
            }
            return n
        }
    }
}

/** Lineárne prevzorkovanie po častiach (stačí na reč pre prepis). Bez závislosti na Androide. */
class Resampler(private val from: Int, private val to: Int) {
    private val step = from.toDouble() / to
    /** Pozícia ďalšieho výstupu; index 0 = posledná vzorka predošlej časti ([prev]), 1.. = nová časť. */
    private var t = 0.0
    private var prev = Float.NaN

    fun process(input: FloatArray, count: Int, emit: (Float) -> Unit) {
        if (count <= 0) return
        if (from == to) { for (i in 0 until count) emit(input[i]); return }
        if (prev.isNaN()) { prev = input[0]; t = 1.0 } // prvý výstup = prvá vzorka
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
