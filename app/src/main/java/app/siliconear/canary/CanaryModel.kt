package app.siliconear.canary

import android.content.Context
import android.os.SystemClock
import app.siliconear.model.ModelManifest
import app.siliconear.model.SpeechModel
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.BuiltinNpuAcceleratorProvider
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.NpuCompatibilityChecker
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Prepis Canary 1B v2 celý na TPU: enkóder → krížová pozornosť → výzva naraz → kroky dekodéra.
 *
 * Model sa načíta pri prvom použití ([preload]) a ostáva v pamäti [keepLoadedMs] po poslednom
 * použití, potom sa uvoľní (~1,5 GB RAM). Všetky modely bežia na jednom vlákne „siliconear-tpu“,
 * LiteRT tak nikdy nevolajú dve vlákna naraz.
 *
 * Rozmery sú pevné (tak sú modely skompilované, hodnoty sú v manifeste): úsek najviac
 * [ModelManifest.maxSamples], dekodér najviac `canary.maxTokens` tokenov vrátane výzvy.
 */
class CanaryModel(
    context: Context,
    override val manifest: ModelManifest,
    private val dir: File,
) : SpeechModel {

    companion object {
        const val ENGINE = "canary-v2"
        private const val NEG = -1e9f

        /** Jedno vlákno pre TPU pre všetky modely. */
        internal val tpu = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "siliconear-tpu") }
        @Volatile var log: (String) -> Unit = {}

        /** Do logcatu vždy, do denníka v appke, ak je otvorený. */
        internal fun note(m: String) {
            android.util.Log.i("SiliconEar", m)
            log(m)
        }
    }

    private val app = context.applicationContext
    private val cfg = manifest.engineConfig
    private val frames = cfg.getInt("frames")
    private val encLen = cfg.getInt("encoderPositions")
    private val maxTok = cfg.getInt("maxTokens")
    private val eos = cfg.getInt("eos")

    override var keepLoadedMs: Long = 15 * 60_000L

    private var unload: ScheduledFuture<*>? = null
    private var loaded: Loaded? = null
    private var mel: LogMel? = null
    private var vocab: List<String> = emptyList()

    private class Loaded(
        val env: Environment,
        val enc: CompiledModel, val cross: CompiledModel, val step: CompiledModel, val prefill: CompiledModel,
    ) {
        val ei: List<TensorBuffer> = enc.createInputBuffers()    // príznaky, maska
        val eo: List<TensorBuffer> = enc.createOutputBuffers()   // skryté stavy
        val si: List<TensorBuffer> = step.createInputBuffers()   // token, pos, cache, cross_kv, enc_mask
        val so: List<TensorBuffer> = step.createOutputBuffers()  // ďalší token, nová cache
        val pi: List<TensorBuffer> = prefill.createInputBuffers()   // tokeny výzvy, cross_kv, enc_mask
        val po: List<TensorBuffer> = prefill.createOutputBuffers()  // prvý token, cache

        fun close() {
            (ei + eo + si + so + pi + po).forEach { runCatching { it.close() } }
            listOf(enc, cross, step, prefill).forEach { runCatching { it.close() } }
            runCatching { env.close() }
        }
    }

    private fun path(role: String) = File(dir, manifest.file(role).name)

    override fun preload(): Future<*> =
        tpu.submit { runCatching { ensureLoaded() }.onFailure { note("${manifest.id}: načítanie zlyhalo: ${it.message}") } }

    override fun transcribe(pcm: ShortArray, request: SpeechModel.Request): Future<String> =
        tpu.submit<String> { run(pcm, request) }

    override fun release() {
        tpu.submit { closeLoaded() }
    }

    private fun ensureLoaded(): Loaded {
        unload?.cancel(false)
        loaded?.let { scheduleUnload(); return it }
        if (mel == null) {
            val bytes = path("mel").readBytes()
            mel = LogMel(FloatArray(bytes.size / 4).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) })
            vocab = path("vocab").readText().split('\n')
        }
        val t0 = SystemClock.elapsedRealtime()
        val env = Environment.create(BuiltinNpuAcceleratorProvider(app, NpuCompatibilityChecker.GoogleTensor))
        val npu = CompiledModel.Options(Accelerator.NPU)
        fun model(role: String) = CompiledModel.create(path(role).absolutePath, npu, env)
        val l = try {
            Loaded(env, model("encoder"), model("cross"), model("step"), model("prefill"))
        } catch (t: Throwable) {
            runCatching { env.close() }
            throw t
        }
        loaded = l
        note("${manifest.id}: modely načítané za ${SystemClock.elapsedRealtime() - t0} ms")
        scheduleUnload()
        return l
    }

    private fun scheduleUnload() {
        unload?.cancel(false)
        unload = tpu.schedule({ note("${manifest.id}: modely uvoľnené po nečinnosti"); closeLoaded() }, keepLoadedMs, TimeUnit.MILLISECONDS)
    }

    private fun closeLoaded() {
        unload?.cancel(false)
        loaded?.close()
        loaded = null
    }

    private fun run(pcm: ShortArray, request: SpeechModel.Request): String {
        require(pcm.size <= manifest.maxSamples) { "úsek je dlhší ako model dovolí" }
        require(manifest.supports(request.source, request.target)) { "model nevie ${request.source} → ${request.target}" }
        if (pcm.isEmpty()) return ""
        val prompt = CanaryPrompt.build(manifest, request)
        val l = ensureLoaded()
        val t0 = SystemClock.elapsedRealtime()
        val feats = FloatArray(frames * LogMel.MELS)
        val valid = mel!!.compute(pcm, feats)
        val mask = IntArray(frames) { if (it < valid) 1 else 0 }
        val positions = LogMel.encoderPositions(valid)
        val encMask = FloatArray(encLen) { if (it < positions) 0f else NEG }

        l.ei[0].writeFloat(feats)
        l.ei[1].writeInt(mask)
        l.enc.run(l.ei, l.eo)
        val t1 = SystemClock.elapsedRealtime()
        // výstup enkódera -> krížová pozornosť -> vstup kroku aj výzvy (bez kopírovania cez Kotlin)
        l.cross.run(listOf(l.eo[0]), listOf(l.si[3]))
        l.si[4].writeFloat(encMask)

        l.pi[0].writeInt(prompt)
        l.prefill.run(listOf(l.pi[0], l.si[3], l.si[4]), l.po)
        var tok = l.po[0].readInt()[0]
        var cacheIn = l.po[1]
        var cacheOut = l.so[1]
        val out = mutableListOf<Int>()
        var pos = prompt.size
        while (tok != eos && pos < maxTok) {
            out += tok
            l.si[0].writeInt(intArrayOf(tok))
            l.si[1].writeInt(intArrayOf(pos))
            l.step.run(listOf(l.si[0], l.si[1], cacheIn, l.si[3], l.si[4]), listOf(l.so[0], cacheOut))
            val tmp = cacheIn; cacheIn = cacheOut; cacheOut = tmp
            // Prvý krok číta cache z výstupu výzvy; ďalej sa prehadzujú dva buffery kroku.
            if (cacheOut === l.po[1]) cacheOut = l.si[2]
            tok = l.so[0].readInt()[0]
            pos++
        }
        val text = out.joinToString("") { vocab.getOrElse(it) { "" } }.replace('▁', ' ').replace(Regex("\\s+"), " ").trim()
        note("${manifest.id}: ${"%.1f".format(pcm.size / manifest.sampleRate.toFloat())} s ${request.source}→${request.target} " +
            "za ${SystemClock.elapsedRealtime() - t0} ms (enkóder ${t1 - t0} ms, ${out.size} tokenov)")
        scheduleUnload()
        return text
    }
}
