package app.siliconear.model

import java.util.concurrent.Future

/**
 * Nainštalovaný model, ktorý vie prepísať úsek zvuku. Každý [ModelManifest.engine] má jednu
 * implementáciu (zatiaľ [app.siliconear.canary.CanaryModel]). Volá sa z ľubovoľného vlákna,
 * implementácia si sama zaistí, že model naraz používa len jedno vlákno.
 */
interface SpeechModel {
    val manifest: ModelManifest

    /** Čo prepisovať: jazyk reči [source], jazyk výstupu [target] (≠ source = preklad), interpunkcia. */
    data class Request(val source: String, val target: String = source, val punctuation: Boolean = true)

    /** Začne načítavať model na pozadí, kým používateľ ešte hovorí. */
    fun preload(): Future<*>

    /** Prepis jedného úseku (16 kHz mono PCM16, najviac [ModelManifest.maxSamples] vzoriek). */
    fun transcribe(pcm: ShortArray, request: Request): Future<String>

    /** Uvoľní model z pamäte hneď. */
    fun release()

    /** Ako dlho ostane model v pamäti po poslednom použití. */
    var keepLoadedMs: Long
}
