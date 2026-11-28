package app.siliconear.canary

import app.siliconear.model.ModelManifest
import app.siliconear.model.SpeechModel

/**
 * The Canary decoder prompt from the manifest: slot order (`canary.prompt`) and token ids (`canary.tokens`).
 * The "source"/"target" slots get a language token, "pnc" follows the punctuation setting, "itn", "timestamp"
 * and "diarize" are off (number normalisation, timestamps and speaker diarization are not used).
 * The prompt length is fixed (the prefill model is compiled for 9 tokens). No Android dependency.
 */
object CanaryPrompt {
    fun build(m: ModelManifest, r: SpeechModel.Request): IntArray {
        val cfg = m.engineConfig
        val slots = cfg.getJSONArray("prompt")
        val tokens = cfg.getJSONObject("tokens")
        fun lang(code: String) = m.languages[code] ?: throw IllegalArgumentException("model doesn't know language $code")
        return IntArray(slots.length()) { i ->
            when (val s = slots.getString(i)) {
                "source" -> lang(r.source)
                "target" -> lang(r.target)
                "pnc" -> tokens.getInt(if (r.punctuation) "pnc" else "nopnc")
                "itn", "timestamp", "diarize" -> tokens.getInt("no$s")
                else -> tokens.getInt(s)
            }
        }
    }
}
