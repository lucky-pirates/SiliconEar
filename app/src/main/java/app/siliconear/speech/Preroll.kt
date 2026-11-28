package app.siliconear.speech

/**
 * Silence before the first speech is not transcribed: until [SpeechGate] hears speech, only the last
 * [maxSamples] of audio are kept (pre-roll). When speech starts, this chunk goes to transcription
 * followed by everything else. The pre-roll keeps the quiet start of the first word (the detector
 * confirms speech only after ~0.3 s of loud sound). The model doesn't get seconds of silence, on which it
 * likes to invent text ("Thank you."), and the first piece is full of speech. No Android dependency.
 */
class Preroll(private val maxSamples: Int) {
    private val frames = ArrayDeque<ShortArray>()
    private var size = 0

    /** Silence dropped before speech (samples). */
    var dropped = 0L
        private set

    fun add(pcm: ShortArray) {
        frames.addLast(pcm)
        size += pcm.size
        while (size - frames.first().size >= maxSamples) {
            val old = frames.removeFirst()
            size -= old.size
            dropped += old.size
        }
    }

    /** Returns the held audio in order and empties itself. */
    fun drain(): List<ShortArray> = frames.toList().also { frames.clear(); size = 0 }
}
