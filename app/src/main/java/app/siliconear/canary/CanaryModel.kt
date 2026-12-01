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
 * Canary 1B v2 transcription fully on the TPU: encoder → cross-attention → prompt at once → decoder steps.
 *
 * The model is loaded on first use ([preload]) and stays in memory for [keepLoadedMs] after the last
 * use, then it is released (~1.5 GB RAM). All TPU models run on one thread, "siliconear-tpu",
 * so LiteRT is never called from two threads at once.
 *
 * Shapes are fixed (that's how the models are compiled; values are in the manifest): a piece of at most
 * [ModelManifest.maxSamples], the decoder at most `canary.maxTokens` tokens including the prompt.
 */
class CanaryModel(
    context: Context,
    override val manifest: ModelManifest,
    private val dir: File,
) : SpeechModel {

    companion object {
        const val ENGINE = "canary-v2"
        private const val NEG = -1e9f

        /** One thread for the TPU, shared by all models. */
        internal val tpu = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "siliconear-tpu") }
        @Volatile var log: (String) -> Unit = {}

        /**
         * Debugging only (set by the debug build's receiver): every piece writes its input and the TPU's
         * intermediate results here as raw little-endian files, for comparison with the reference on a PC.
         */
        @Volatile var dumpDir: File? = null
        private var dumpCount = 0

        private fun dump(dir: File, name: String, bytes: ByteBuffer) {
            dir.mkdirs()
            File(dir, name).outputStream().use { it.channel.write(bytes.also { b -> b.rewind() }) }
        }
        private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
        private fun floats(a: FloatArray) = le(a.size * 4).apply { asFloatBuffer().put(a) }
        private fun ints(a: IntArray) = le(a.size * 4).apply { asIntBuffer().put(a) }
        private fun shorts(a: ShortArray) = le(a.size * 2).apply { asShortBuffer().put(a) }

        /** Always to logcat, and to the in-app log when it is open. */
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
        val ei: List<TensorBuffer> = enc.createInputBuffers()    // features, mask
        val eo: List<TensorBuffer> = enc.createOutputBuffers()   // hidden states
        val si: List<TensorBuffer> = step.createInputBuffers()   // token, pos, cache, cross_kv, enc_mask
        val so: List<TensorBuffer> = step.createOutputBuffers()  // next token, new cache
        val pi: List<TensorBuffer> = prefill.createInputBuffers()   // prompt tokens, cross_kv, enc_mask
        val po: List<TensorBuffer> = prefill.createOutputBuffers()  // first token, cache

        fun close() {
            (ei + eo + si + so + pi + po).forEach { runCatching { it.close() } }
            listOf(enc, cross, step, prefill).forEach { runCatching { it.close() } }
            runCatching { env.close() }
        }
    }

    private fun path(role: String) = File(dir, manifest.file(role).name)

    override fun preload(): Future<*> =
        tpu.submit { runCatching { ensureLoaded() }.onFailure { note("${manifest.id}: loading failed: ${it.message}") } }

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
        note("${manifest.id}: models loaded in ${SystemClock.elapsedRealtime() - t0} ms")
        scheduleUnload()
        return l
    }

    private fun scheduleUnload() {
        unload?.cancel(false)
        unload = tpu.schedule({ note("${manifest.id}: models released after inactivity"); closeLoaded() }, keepLoadedMs, TimeUnit.MILLISECONDS)
    }

    private fun closeLoaded() {
        unload?.cancel(false)
        loaded?.close()
        loaded = null
    }

    private fun run(pcm: ShortArray, request: SpeechModel.Request): String {
        require(pcm.size <= manifest.maxSamples) { "piece is longer than the model allows" }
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
        // encoder output -> cross-attention -> input of both step and prompt (no copy through Kotlin)
        l.cross.run(listOf(l.eo[0]), listOf(l.si[3]))
        l.si[4].writeFloat(encMask)

        l.pi[0].writeInt(prompt)
        // The decoder cache is one buffer for the whole piece: the prompt writes it and every step reads and
        // updates it in place (each output depends only on the same input position, which the TPU has read).
        // Switching between buffers made the TPU runtime re-attach them on every step ("ThrBufferHandle does
        // not match the attached buffer", twice per token in logcat) for the same result.
        val cache = l.si[2]
        l.prefill.run(listOf(l.pi[0], l.si[3], l.si[4]), listOf(l.po[0], cache))
        var tok = l.po[0].readInt()[0]
        dumpDir?.let { d ->
            val p = "piece${dumpCount++}_"
            dump(d, p + "pcm.s16", shorts(pcm))
            dump(d, p + "feats.f32", floats(feats))
            dump(d, p + "mask.i32", ints(mask))
            dump(d, p + "enc.f32", floats(l.eo[0].readFloat()))
            dump(d, p + "encmask.f32", floats(encMask))
            dump(d, p + "prompt.i32", ints(prompt))
            dump(d, p + "first.i32", ints(intArrayOf(tok)))
            note("${manifest.id}: dumped $p (valid frames $valid, encoder positions $positions, first token $tok)")
        }
        val out = mutableListOf<Int>()
        var pos = prompt.size
        while (tok != eos && pos < maxTok) {
            out += tok
            l.si[0].writeInt(intArrayOf(tok))
            l.si[1].writeInt(intArrayOf(pos))
            l.step.run(listOf(l.si[0], l.si[1], cache, l.si[3], l.si[4]), listOf(l.so[0], cache))
            tok = l.so[0].readInt()[0]
            pos++
        }
        val text = out.joinToString("") { vocab.getOrElse(it) { "" } }.replace('▁', ' ').replace(Regex("\\s+"), " ").trim()
        note("${manifest.id}: ${"%.1f".format(pcm.size / manifest.sampleRate.toFloat())} s ${request.source}→${request.target} " +
            "in ${SystemClock.elapsedRealtime() - t0} ms (encoder ${t1 - t0} ms, ${out.size} tokens)")
        scheduleUnload()
        return text
    }
}
