package app.siliconear.model

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Model repository on the Hugging Face Hub: `index.json` with the list of manifests and the model files
 * in folders named by id (`<id>/<file>`). The app downloads the index on request and stores it as
 * `files/catalog.json`; catalog = bundled models + the index (the index wins).
 *
 * Index: `{"format": 1, "models": [ <manifest>, … ]}`; a file without `url` is downloaded from `BASE/<id>/<name>`.
 */
object ModelRepo {
    /** The model repository (Hugging Face, main branch). */
    const val BASE = "https://huggingface.co/lucky-pirates/SiliconEar/resolve/main/"
    private const val INDEX = "index.json"

    private fun cache(c: Context) = File(c.filesDir, "catalog.json")

    /** URL of a model file. */
    fun url(m: ModelManifest, f: ModelManifest.ModelFile): String = f.url ?: "$BASE${m.id}/${f.name}"

    /** Models from the last downloaded index (empty until the index is downloaded). */
    fun cached(c: Context): List<ModelManifest> = runCatching { parse(cache(c).readText()) }.getOrDefault(emptyList())

    fun parse(json: String): List<ModelManifest> {
        val o = JSONObject(json)
        val a = o.getJSONArray("models")
        return List(a.length()) { i -> runCatching { ModelManifest.parse(a.getJSONObject(i).toString()) }.getOrNull() }.filterNotNull()
    }

    /** Downloads the index (off the main thread). Returns the number of models or throws a network error. */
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
