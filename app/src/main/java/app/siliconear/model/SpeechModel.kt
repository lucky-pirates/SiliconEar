package app.siliconear.model

import java.util.concurrent.Future

/**
 * An installed model that can transcribe a piece of audio. Each [ModelManifest.engine] has one
 * implementation (Canary, Parakeet, Whisper). Callable from any thread; the implementation makes
 * sure the model is used by one thread at a time.
 */
interface SpeechModel {
    val manifest: ModelManifest

    /** What to transcribe: spoken language [source], output language [target] (≠ source = translation), punctuation. */
    data class Request(val source: String, val target: String = source, val punctuation: Boolean = true)

    /** Starts loading the model in the background while the user is still speaking. */
    fun preload(): Future<*>

    /** Transcribes one piece (16 kHz mono PCM16, at most [ModelManifest.maxSamples] samples). */
    fun transcribe(pcm: ShortArray, request: Request): Future<String>

    /** Releases the model from memory right away. */
    fun release()

    /** How long the model stays in memory after its last use. */
    var keepLoadedMs: Long
}
