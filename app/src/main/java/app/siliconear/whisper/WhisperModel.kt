package app.siliconear.whisper

import android.content.Context
import android.os.SystemClock
import app.siliconear.canary.CanaryModel
import app.siliconear.model.Languages
import app.siliconear.model.ModelManifest
import app.siliconear.model.SpeechModel
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.BuiltinNpuAcceleratorProvider
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.NpuCompatibilityChecker
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Whisper on the CPU (LiteRT, XNNPACK), models from `tools/models/whisper/export_whisper.py`:
 * encoder (raw 30 s audio → hidden states, log-mel is part of the model) → cross-attention →
 * decoder steps with a fixed cache. The language is given or detected from the first step; translation
 * only into English (the "translate" task).
 */
class WhisperModel(
    context: Context,
    override val manifest: ModelManifest,
    private val dir: File,
) : SpeechModel {

    companion object {
        const val ENGINE = "whisper"
        /** Whisper on the CPU runs on its own thread; a model with TPU parts shares the TPU thread with the others. */
        private val cpuThread = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "siliconear-cpu") }
        private fun note(m: String) = android.util.Log.i("SiliconEar", m)
    }

    private val app = context.applicationContext
    /** Some parts run on the TPU (encoder and cross-attention compiled for Google Tensor). */
    private val onNpu = manifest.accelerator == "npu" || manifest.files.any { it.accelerator == "npu" }
    private val cpu = if (onNpu) CanaryModel.tpu else cpuThread
    private val cfg = manifest.engineConfig
    private val sot = cfg.getInt("sot")
    private val transcribe = cfg.getInt("transcribe")
    private val translate = cfg.getInt("translate")
    private val noTimestamps = cfg.getInt("notimestamps")
    private val eot = cfg.getInt("eot")
    private val maxTok = cfg.getInt("maxTokens")
    private val langIds = manifest.languages
    private val langCodes = langIds.entries.associate { it.value to it.key }

    override var keepLoadedMs: Long = 15 * 60_000L

    private var unload: ScheduledFuture<*>? = null
    private var loaded: Loaded? = null
    private var vocab: List<String> = emptyList()

    private class Loaded(val enc: CompiledModel, val cross: CompiledModel, val step: CompiledModel, val env: Environment?) {
        val ei: List<TensorBuffer> = enc.createInputBuffers()      // audio [1, 480000]
        val eo: List<TensorBuffer> = enc.createOutputBuffers()     // hidden states
        val co: List<TensorBuffer> = cross.createOutputBuffers()
        val si: List<TensorBuffer> = step.createInputBuffers()     // token, position, cache, cross
        val so: List<TensorBuffer> = step.createOutputBuffers()    // next token, language, cache (order is checked)
        // The cache is the only float output (reading it as int fails); the other two are tokens.
        var cache = so.indexOfFirst { runCatching { it.readInt() }.isFailure }.takeIf { it >= 0 } ?: 2
        var next = (0..2).first { it != cache }
        var lang = (0..2).last { it != cache }
        var zeros: FloatArray? = null

        fun close() {
            (ei + eo + co + si + so).forEach { runCatching { it.close() } }
            listOf(enc, cross, step).forEach { runCatching { it.close() } }
            runCatching { env?.close() }
        }
    }

    private fun path(role: String) = File(dir, manifest.file(role).name)

    override fun preload(): Future<*> =
        cpu.submit { runCatching { ensureLoaded() }.onFailure { note("${manifest.id}: loading failed: ${it.message}") } }

    override fun transcribe(pcm: ShortArray, request: SpeechModel.Request): Future<String> =
        cpu.submit<String> { run(pcm, request) }

    override fun release() {
        cpu.submit { closeLoaded() }
    }

    private fun ensureLoaded(): Loaded {
        unload?.cancel(false)
        loaded?.let { scheduleUnload(); return it }
        if (vocab.isEmpty()) vocab = path("vocab").readText().split('\n')
        val t0 = SystemClock.elapsedRealtime()
        val cacheDir = File(app.cacheDir, "xnnpack").apply { mkdirs() }
        // parts compiled for the TPU (file accelerator "npu") need the NPU environment
        val env = if (onNpu) Environment.create(BuiltinNpuAcceleratorProvider(app, NpuCompatibilityChecker.GoogleTensor)) else null
        fun model(role: String): CompiledModel {
            val f = manifest.file(role)
            if ((f.accelerator ?: manifest.accelerator) == "npu") {
                return CompiledModel.create(path(role).absolutePath, CompiledModel.Options(Accelerator.NPU), env!!)
            }
            val o = CompiledModel.Options(Accelerator.CPU)
            o.cpuOptions = CompiledModel.CpuOptions(Runtime.getRuntime().availableProcessors().coerceIn(2, 4), null,
                File(cacheDir, "${manifest.id}-$role.cache").absolutePath)
            return CompiledModel.create(path(role).absolutePath, o)
        }
        val l = try {
            Loaded(model("encoder"), model("cross"), model("step"), env)
        } catch (t: Throwable) {
            runCatching { env?.close() }
            throw t
        }
        loaded = l
        note("${manifest.id}: loaded (${if (onNpu) "TPU + CPU" else "CPU"}) in ${SystemClock.elapsedRealtime() - t0} ms")
        scheduleUnload()
        return l
    }

    private fun scheduleUnload() {
        unload?.cancel(false)
        unload = cpu.schedule({ note("${manifest.id}: released after inactivity"); closeLoaded() }, keepLoadedMs, TimeUnit.MILLISECONDS)
    }

    private fun closeLoaded() {
        unload?.cancel(false)
        loaded?.close()
        loaded = null
    }

    /** One decoder step; the cache alternates between the input and output buffer. */
    private inner class Decoder(val l: Loaded) {
        var cacheIn: TensorBuffer = l.si[2]
        var cacheOut: TensorBuffer = l.so[l.cache]

        fun step(token: Int, pos: Int): Pair<Int, Int> {
            l.si[0].writeInt(intArrayOf(token))
            l.si[1].writeInt(intArrayOf(pos))
            val outs = l.so.toMutableList().also { it[l.cache] = cacheOut }
            l.step.run(listOf(l.si[0], l.si[1], cacheIn, l.si[3]), outs)
            val t = cacheIn; cacheIn = cacheOut; cacheOut = t
            return l.so[l.next].readInt()[0] to l.so[l.lang].readInt()[0]
        }
    }

    private fun run(pcm: ShortArray, request: SpeechModel.Request): String {
        require(pcm.size <= manifest.maxSamples) { "piece is longer than the model allows" }
        if (pcm.isEmpty()) return ""
        val l = ensureLoaded()
        val t0 = SystemClock.elapsedRealtime()
        val audio = FloatArray(manifest.maxSamples)
        for (i in pcm.indices) audio[i] = pcm[i] / 32768f
        l.ei[0].writeFloat(audio)
        l.enc.run(l.ei, l.eo)
        l.cross.run(listOf(l.eo[0]), listOf(l.si[3]))
        val t1 = SystemClock.elapsedRealtime()

        // empty cache (input buffer); the output buffer is overwritten completely
        if (l.zeros == null) l.zeros = FloatArray(cacheSize())
        l.si[2].writeFloat(l.zeros!!)
        val dec = Decoder(l)
        val first = dec.step(sot, 0)
        val detected = identifyOutputs(l, first)
        val lang = if (request.source == Languages.AUTO) detected else langIds[request.source] ?: detected
        val task = if (request.target != request.source && request.target == "en") translate else transcribe
        var pos = 1
        var tok = 0
        for (t in intArrayOf(lang, task, noTimestamps)) { tok = dec.step(t, pos).first; pos++ }
        val out = ArrayList<Int>()
        while (tok != eot && tok < eot && pos < maxTok) {
            out += tok
            tok = dec.step(tok, pos).first
            pos++
        }
        val text = ByteLevel.decode(out.map { vocab.getOrElse(it) { "" } }).replace(Regex("\\s+"), " ").trim()
        note("${manifest.id}: ${"%.1f".format(pcm.size / manifest.sampleRate.toFloat())} s ${langCodes[lang]}→${request.target} " +
            "in ${SystemClock.elapsedRealtime() - t0} ms (encoder ${t1 - t0} ms, ${out.size} tokens)")
        scheduleUnload()
        return text
    }

    /** Cache size: layers × 2 × heads × tokens × head size (from the manifest). */
    private fun cacheSize(): Int = cfg.getInt("layers") * 2 * cfg.getInt("heads") * maxTok * cfg.getInt("headDim")

    /**
     * The order of the step outputs in the model signature is not guaranteed: the first step tells which
     * output is the language (a token from the language range) and which the next token. Returns the detected language.
     */
    private fun identifyOutputs(l: Loaded, first: Pair<Int, Int>): Int {
        val a = first.first
        val b = first.second
        return if (a in langCodes && b !in langCodes) { val t = l.next; l.next = l.lang; l.lang = t; a } else b
    }
}
