package app.siliconear.speech

/**
 * The dictation dialog asks the recognition service in this same process for its session, and the
 * SpeechRecognizer API has no call to change a running session. Through here the dialog switches the
 * silence ending of its own microphone session while listening. Sessions of other apps never register.
 */
object OwnSession {
    @Volatile private var current: Recognition? = null

    /** Silence ends the dialog's dictation (the dialog sets it to true for every new dictation). */
    @Volatile var autoStop = true
        set(value) {
            field = value
            current?.endpointing = value
        }

    internal fun attach(r: Recognition) {
        current = r
        r.endpointing = autoStop
    }

    internal fun detach(r: Recognition?) {
        if (r != null && current === r) current = null
    }
}
