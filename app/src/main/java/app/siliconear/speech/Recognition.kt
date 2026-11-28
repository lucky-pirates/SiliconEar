package app.siliconear.speech

import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import app.siliconear.model.SpeechModel
import java.util.concurrent.Executors

/**
 * Jedna požiadavka na prepis: zvuk z [input] → rozpoznanie reči ([SpeechGate]) → úseky v pauzách
 * ([PieceSplitter], do dĺžky, ktorú model prepíše naraz) → model. Úseky sa prepisujú už počas
 * nahrávania, po každom prídu čiastočné výsledky. Udalosti [listener] chodia na hlavnom vlákne.
 */
class Recognition(
    private val model: SpeechModel,
    private val request: SpeechModel.Request,
    private val input: AudioInput,
    private val options: Options,
    private val listener: Listener,
) {
    data class Options(
        /** Opravy a slovník používateľa (na čiastočný aj konečný text). */
        val fixer: TextFixer = TextFixer(),
        val partialResults: Boolean = false,
        /** Zastaviť po tichu (vlastný mikrofón); pri zvuku od appky rozhoduje koniec rúry. */
        val endpointing: Boolean = true,
        val silenceMs: Long = 2_000,
        val minLengthMs: Long = 0,
        /** Bez reči sa nahrávanie po tomto čase skončí (chyba SPEECH_TIMEOUT). */
        val noSpeechMs: Long = 8_000,
        /** Úsek sa strihá v najtichšom mieste medzi týmto a najväčšou dĺžkou modelu. */
        val minPieceMs: Long = 6_000,
    )

    companion object {
        /**
         * Hlasitosť v onRms je posunutá tak, že hodnota nad touto hranicou znamená „úsek je reč“
         * podľa toho istého [SpeechGate], ktorý ukončuje nahrávanie po tichu. Okno na diktovanie
         * z toho počíta odpočet ticha bez vlastnej udalosti mimo API SpeechRecognizer.
         */
        const val SPEECH_RMS_DB = 2.5f

        /** Najviac toľko úsekov môže čakať na prepis, potom čítanie zvuku počká. */
        private const val MAX_PENDING = 3
    }

    interface Listener {
        fun onReady()
        fun onBeginningOfSpeech()
        /** Hlasitosť v dB v rozsahu, ktorý appky čakajú od SpeechRecognizer (≈ −2 … 10). */
        fun onRms(rmsDb: Float)
        fun onPartial(text: String)
        fun onEndOfSpeech()
        fun onResult(text: String)
        /** Kód SpeechRecognizer.ERROR_*. Po chybe už nič nepríde. */
        fun onError(code: Int, message: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "siliconear-recognition") }
    private val rate = AudioInput.RATE
    private val gate = SpeechGate(rate)
    private val splitter = PieceSplitter(
        sampleRate = rate,
        // Model môže chcieť dlhšie úseky (Whisper spracúva vždy celé 30 s okno).
        minSamples = (model.manifest.minPieceSamples ?: (options.minPieceMs * rate / 1000).toInt())
            .coerceAtMost(model.manifest.maxSamples * 3 / 4),
        maxSamples = model.manifest.maxSamples,
        onPiece = ::onPiece,
    )
    private val parts = mutableListOf<String>()
    /** Úseky odovzdané na prepis, ktoré ešte nezačali. */
    private val pending = java.util.concurrent.atomic.AtomicInteger()
    /** Ticho pred prvou rečou: drží sa len posledná sekunda (pozri [Preroll]). */
    private val preroll = Preroll(rate)
    @Volatile private var finished = false
    private var elapsedMs = 0L
    private var lastSpeechMs = -1L
    private var began = false

    /** Skončila (výsledok, chyba alebo zrušenie). */
    val done get() = finished

    fun start() {
        model.preload()
        post { listener.onReady() }
        input.start(object : AudioInput.Sink {
            override fun onFrame(pcm: ShortArray) = frame(pcm)
            override fun onEnd(error: Int?, message: String?) = end(error, message)
        })
    }

    /** Používateľ dohovoril (tlačidlo); výsledok príde po prepise zvyšku. */
    fun stop() = input.stop()

    /** Zrušiť bez výsledku. */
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

    // ---- vlákno zvuku ----

    private fun frame(pcm: ShortArray): Boolean {
        // Brzda: zo súboru sa číta rýchlejšie, ako sa prepisuje – čakajúce úseky by sa hromadili v pamäti.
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
                if (preroll.dropped > 0) android.util.Log.i("SiliconEar", "ticho pred rečou vynechané: ${"%.1f".format(preroll.dropped / rate.toFloat())} s")
                held.forEach(splitter::write)
            }
            splitter.write(pcm)
        }
        if (!options.endpointing) return true
        if (gate.heard && elapsedMs - lastSpeechMs >= options.silenceMs && elapsedMs >= options.minLengthMs) return false
        if (!gate.heard && elapsedMs >= options.noSpeechMs) return false
        return true
    }

    private fun end(error: Int?, message: String?) {
        if (finished) return
        if (error != null) { fail(error, message ?: "chyba zvuku"); return }
        post { if (!finished) listener.onEndOfSpeech() }
        if (!gate.heard) {
            fail(if (options.endpointing) SpeechRecognizer.ERROR_SPEECH_TIMEOUT else SpeechRecognizer.ERROR_NO_MATCH, "nezachytila sa reč")
            return
        }
        splitter.finish()
    }

    // ---- úseky: v poradí na vlákne prepisu ----

    private fun onPiece(pcm: ShortArray, last: Boolean) {
        if (finished) return
        pending.incrementAndGet()
        runCatching {
            worker.execute {
                pending.decrementAndGet()
                if (finished) return@execute
                val text = runCatching { if (pcm.isEmpty()) "" else model.transcribe(pcm, request).get() }
                    .getOrElse { e -> fail(SpeechRecognizer.ERROR_SERVER, "prepis zlyhal: ${e.cause?.message ?: e.message}"); return@execute }
                if (text.isNotBlank()) parts += text
                val joined = options.fixer.apply(parts.joinToString(" ").replace(Regex("\\s+"), " ").trim())
                when {
                    !last -> if (options.partialResults && joined.isNotEmpty()) post { if (!finished) listener.onPartial(joined) }
                    joined.isEmpty() -> fail(SpeechRecognizer.ERROR_NO_MATCH, "v reči sa nenašli slová")
                    else -> { finished = true; worker.shutdown(); post { listener.onResult(joined) } }
                }
            }
        }
    }
}
