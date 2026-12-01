package app.siliconear.speech

import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import app.siliconear.model.SpeechModel
import java.util.concurrent.Executors

/**
 * One transcription request: audio from [input] → speech detection ([SpeechGate]) → pieces cut at pauses
 * ([PieceSplitter], up to the length the model transcribes at once) → model. Pieces are transcribed while
 * still recording, partial results follow each piece. [listener] events arrive on the main thread.
 */
class Recognition(
    private val model: SpeechModel,
    private val request: SpeechModel.Request,
    private val input: AudioInput,
    private val options: Options,
    private val listener: Listener,
) {
    data class Options(
        /** The user's corrections and dictionary (applied to partial and final text). */
        val fixer: TextFixer = TextFixer(),
        val partialResults: Boolean = false,
        /** Stop after silence (own microphone); with audio from the app, the end of the pipe decides. */
        val endpointing: Boolean = true,
        val silenceMs: Long = 2_000,
        val minLengthMs: Long = 0,
        /** Without speech, recording ends after this time (error SPEECH_TIMEOUT). */
        val noSpeechMs: Long = 8_000,
        /** A piece is cut at the quietest point between this and the model's maximum length. */
        val minPieceMs: Long = 6_000,
    )

    companion object {
        /**
         * The level reported in onRms is shifted so that a value above this threshold means "this frame
         * is speech" according to the same [SpeechGate] that ends recording after silence. The dictation
         * dialog derives the silence countdown from it without an event outside the SpeechRecognizer API.
         */
        const val SPEECH_RMS_DB = 2.5f

        /** At most this many pieces may wait for transcription, then reading audio pauses. */
        private const val MAX_PENDING = 3
    }

    interface Listener {
        fun onReady()
        fun onBeginningOfSpeech()
        /** Level in dB in the range apps expect from SpeechRecognizer (≈ −2 … 10). */
        fun onRms(rmsDb: Float)
        fun onPartial(text: String)
        fun onEndOfSpeech()
        fun onResult(text: String)
        /** SpeechRecognizer.ERROR_* code. Nothing follows after an error. */
        fun onError(code: Int, message: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "siliconear-recognition") }
    private val rate = AudioInput.RATE
    private val gate = SpeechGate(rate)
    private val splitter = PieceSplitter(
        sampleRate = rate,
        // A model may want longer pieces (Whisper always processes a full 30 s window).
        minSamples = (model.manifest.minPieceSamples ?: (options.minPieceMs * rate / 1000).toInt())
            .coerceAtMost(model.manifest.maxSamples * 3 / 4),
        maxSamples = model.manifest.maxSamples,
        onPiece = ::onPiece,
    )
    private val parts = mutableListOf<String>()
    /** Pieces handed over for transcription that haven't started yet. */
    private val pending = java.util.concurrent.atomic.AtomicInteger()
    /** Silence before the first speech: only the last second is kept (see [Preroll]). */
    private val preroll = Preroll(rate)
    @Volatile private var finished = false
    private var elapsedMs = 0L
    private var lastSpeechMs = -1L
    private var began = false

    /** Finished (result, error or cancelled). */
    val done get() = finished

    /**
     * Whether silence (and no speech at all) ends recording; the dictation windows switch it while
     * listening. Switched back on, silence is counted from that moment, so an earlier pause doesn't
     * end the dictation at once.
     */
    @Volatile var endpointing: Boolean = options.endpointing
        set(value) {
            if (value && !field) rearm = true
            field = value
        }
    @Volatile private var rearm = false
    /** Stream time from which silence and "no speech yet" are counted (see [endpointing]). */
    private var silenceFrom = 0L

    fun start() {
        model.preload()
        post { listener.onReady() }
        input.start(object : AudioInput.Sink {
            override fun onFrame(pcm: ShortArray) = frame(pcm)
            override fun onEnd(error: Int?, message: String?) = end(error, message)
        })
    }

    /** The user is done speaking (button); the result follows once the rest is transcribed. */
    fun stop() = input.stop()

    /** Cancel without a result. */
    fun cancel() {
        finished = true
        input.stop()
        worker.shutdownNow()
    }

    private fun post(block: () -> Unit) = main.post { block() }

    private fun fail(code: Int, message: String) {
        if (finished) return
        finished = true
        input.stop()
        worker.shutdownNow()
        main.post { listener.onError(code, message) }
    }

    // ---- audio thread ----

    private fun frame(pcm: ShortArray): Boolean {
        // Back-pressure: a file is read faster than it is transcribed, waiting pieces would pile up in memory.
        while (pending.get() >= MAX_PENDING && !finished) Thread.sleep(20)
        if (finished) return false
        val f = gate.frame(pcm)
        elapsedMs += pcm.size * 1000L / rate
        if (f.speech) lastSpeechMs = elapsedMs
        val rms = (SPEECH_RMS_DB + (f.db - f.threshold) * 0.3).toFloat().coerceIn(-2f, 10f)
        post { if (!finished) listener.onRms(rms) }
        if (gate.heard && !began) {
            began = true
            post { if (!finished) listener.onBeginningOfSpeech() }
        }
        if (!gate.heard) {
            preroll.add(pcm)
        } else {
            val held = preroll.drain()
            if (held.isNotEmpty()) {
                if (preroll.dropped > 0) android.util.Log.i("SiliconEar", "silence before speech skipped: ${"%.1f".format(preroll.dropped / rate.toFloat())} s")
                held.forEach(splitter::write)
            }
            splitter.write(pcm)
        }
        if (rearm) { rearm = false; silenceFrom = elapsedMs }
        if (!endpointing) return true
        val quietSince = maxOf(lastSpeechMs, silenceFrom)
        if (gate.heard && elapsedMs - quietSince >= options.silenceMs && elapsedMs >= options.minLengthMs) return false
        if (!gate.heard && elapsedMs - silenceFrom >= options.noSpeechMs) return false
        return true
    }

    private fun end(error: Int?, message: String?) {
        if (finished) return
        if (error != null) { fail(error, message ?: "chyba zvuku"); return }
        post { if (!finished) listener.onEndOfSpeech() }
        if (!gate.heard) {
            fail(if (endpointing) SpeechRecognizer.ERROR_SPEECH_TIMEOUT else SpeechRecognizer.ERROR_NO_MATCH, "no speech heard")
            return
        }
        splitter.finish()
    }

    // ---- pieces: in order on the transcription thread ----

    private fun onPiece(pcm: ShortArray, last: Boolean) {
        if (finished) return
        pending.incrementAndGet()
        runCatching {
            worker.execute {
                pending.decrementAndGet()
                if (finished) return@execute
                val text = runCatching { if (pcm.isEmpty()) "" else model.transcribe(pcm, request).get() }
                    .getOrElse { e -> fail(SpeechRecognizer.ERROR_SERVER, "transcription failed: ${e.cause?.message ?: e.message}"); return@execute }
                if (text.isNotBlank()) parts += text
                val joined = options.fixer.apply(parts.joinToString(" ").replace(Regex("\\s+"), " ").trim())
                when {
                    !last -> if (options.partialResults && joined.isNotEmpty()) post { if (!finished) listener.onPartial(joined) }
                    joined.isEmpty() -> fail(SpeechRecognizer.ERROR_NO_MATCH, "no words found in the speech")
                    else -> { finished = true; worker.shutdown(); post { listener.onResult(joined) } }
                }
            }
        }
    }
}
