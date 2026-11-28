package app.siliconear.model

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Repozitár modelov na Hugging Face Hub: `index.json` so zoznamom manifestov a súbory modelov
 * v priečinkoch podľa id (`<id>/<súbor>`). Appka index stiahne na požiadanie a uloží ako
 * `files/catalog.json`; katalóg = modely v appke + z indexu (novšia verzia vyhráva).
 *
 * Index: `{"format": 1, "models": [ <manifest>, … ]}`; súbor bez `url` sa sťahuje z `BASE/<id>/<name>`.
 */
object ModelRepo {
    /** Repozitár s modelmi (Hugging Face, vetva main). */
    const val BASE = "https://huggingface.co/lucky-pirates/SiliconEar/resolve/main/"
    private const val INDEX = "index.json"

    private fun cache(c: Context) = File(c.filesDir, "catalog.json")

    /** Adresa súboru modelu. */
    fun url(m: ModelManifest, f: ModelManifest.ModelFile): String = f.url ?: "$BASE${m.id}/${f.name}"

    /** Modely z posledného stiahnutého indexu (prázdne, kým sa index nestiahne). */
    fun cached(c: Context): List<ModelManifest> = runCatching { parse(cache(c).readText()) }.getOrDefault(emptyList())

    fun parse(json: String): List<ModelManifest> {
        val o = JSONObject(json)
        val a = o.getJSONArray("models")
        return List(a.length()) { i -> runCatching { ModelManifest.parse(a.getJSONObject(i).toString()) }.getOrNull() }.filterNotNull()
    }

    /** Stiahne index (mimo hlavného vlákna). Vracia počet modelov, alebo vyhodí chybu siete. */
    fun refresh(c: Context): Int {
        val conn = URL(BASE + INDEX).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        try {
            check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val models = parse(text)
            cache(c).writeText(text)
            return models.size
        } finally {
            conn.disconnect()
        }
    }
}
