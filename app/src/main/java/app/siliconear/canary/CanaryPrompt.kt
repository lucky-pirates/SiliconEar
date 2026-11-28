package app.siliconear.canary

import app.siliconear.model.ModelManifest
import app.siliconear.model.SpeechModel

/**
 * Výzva dekodéra Canary z manifestu: poradie miest (`canary.prompt`) a ID tokenov (`canary.tokens`).
 * Miesta „source“/„target“ dostanú token jazyka, „pnc“ podľa interpunkcie, „itn“, „timestamp“
 * a „diarize“ sú vypnuté (normalizácia čísel, časové značky a rozlíšenie rečníkov sa nepoužívajú).
 * Dĺžka výzvy je pevná (model prefill je skompilovaný na 9 tokenov). Bez závislosti na Androide.
 */
object CanaryPrompt {
    fun build(m: ModelManifest, r: SpeechModel.Request): IntArray {
        val cfg = m.engineConfig
        val slots = cfg.getJSONArray("prompt")
        val tokens = cfg.getJSONObject("tokens")
        fun lang(code: String) = m.languages[code] ?: throw IllegalArgumentException("model nepozná jazyk $code")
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
