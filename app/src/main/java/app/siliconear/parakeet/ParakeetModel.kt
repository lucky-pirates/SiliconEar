package app.siliconear.parakeet

import android.content.Context
import android.os.SystemClock
import app.siliconear.canary.CanaryModel
import app.siliconear.canary.LogMel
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
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Parakeet TDT (Token-and-Duration Transducer), models from `tools/models/parakeet/export_parakeet.py`:
 * encoder on the TPU (log-mel like Canary, 10 s window with a mask), prediction network (LSTM) and joint on the CPU.
 * Greedy TDT: for each frame the joint picks a token and a duration; blank advances at least one frame, an emitted
 * token advances the decoder and the position moves by the predicted duration. The model detects the language itself.
 */
class ParakeetModel(
    context: Context,
    override val manifest: ModelManifest,
    private val dir: File,
) : SpeechModel {

    companion object {
        const val ENGINE = "parakeet-tdt"
        private fun note(m: String) = android.util.Log.i("SiliconEar", m)
    }

    private val app = context.applicationContext
    private val cfg = manifest.engineConfig
    private val blank = cfg.getInt("blank")
    private val durations = cfg.getJSONArray("durations").let { a -> IntArray(a.length()) { a.getInt(it) } }
    private val layers = cfg.getInt("layers")
    private val hidden = cfg.getInt("hidden")
    private val frames = cfg.getInt("frames")
    private val encLen = cfg.getInt("encoderPositions")
    private val maxSymbols = cfg.optInt("maxSymbols", 10)

    override var keepLoadedMs: Long = 15 * 60_000L

    private val tpu get() = CanaryModel.tpu
    private var unload: ScheduledFuture<*>? = null
    private var loaded: Loaded? = null
    private var mel: LogMel? = null
    private var vocab: List<String> = emptyList()

    private class Loaded(val env: Environment, val enc: CompiledModel, val dec: CompiledModel, val joint: CompiledModel) {
        val ei: List<TensorBuffer> = enc.createInputBuffers()     // features, mask
        val eo: List<TensorBuffer> = enc.createOutputBuffers()    // encoder projection [125, 640]
        val di: List<TensorBuffer> = dec.createInputBuffers()     // token [1,1], state [2, L, 1, H]
        val dout: List<TensorBuffer> = dec.createOutputBuffers()  // [H + 2·L·H]: network output, then the new state
        val ji: List<TensorBuffer> = joint.createInputBuffers()   // encoder frame, decoder output
        val jo: List<TensorBuffer> = joint.createOutputBuffers()  // [token, duration index]

        fun close() {
            (ei + eo + di + dout + ji + jo).forEach { runCatching { it.close() } }
            listOf(enc, dec, joint).forEach { runCatching { it.close() } }
            runCatching { env.close() }
        }
    }

    private fun path(role: String) = File(dir, manifest.file(role).name)

    override fun preload(): Future<*> =
        tpu.submit { runCatching { ensureLoaded() }.onFailure { note("${manifest.id}: loading failed: ${it.message}") } }

    override fun transcribe(pcm: ShortArray, request: SpeechModel.Request): Future<String> =
        tpu.submit<String> { run(pcm) }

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
        val l = try {
            val enc = CompiledModel.create(path("encoder").absolutePath, CompiledModel.Options(Accelerator.NPU), env)
            val cpu = CompiledModel.Options(Accelerator.CPU)
            Loaded(env, enc, CompiledModel.create(path("decoder").absolutePath, cpu), CompiledModel.create(path("joint").absolutePath, cpu))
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

    /** Prediction network step: returns the network output [H] and the new state [2·L·H]. */
    private fun decoderStep(l: Loaded, token: Int, state: FloatArray): Pair<FloatArray, FloatArray> {
        l.di[0].writeInt(intArrayOf(token))
        l.di[1].writeFloat(state)
        l.dec.run(l.di, l.dout)
        val v = l.dout[0].readFloat()
        return v.copyOfRange(0, hidden) to v.copyOfRange(hidden, v.size)
    }

    private fun run(pcm: ShortArray): String {
        require(pcm.size <= manifest.maxSamples) { "piece is longer than the model allows" }
        if (pcm.isEmpty()) return ""
        val l = ensureLoaded()
        val t0 = SystemClock.elapsedRealtime()
        val feats = FloatArray(frames * LogMel.MELS)
        val valid = mel!!.compute(pcm, feats)
        l.ei[0].writeFloat(feats)
        l.ei[1].writeInt(IntArray(frames) { if (it < valid) 1 else 0 })
        l.enc.run(l.ei, l.eo)
        val enc = l.eo[0].readFloat()                       // [125 × 640]
        val t1 = SystemClock.elapsedRealtime()
        val positions = LogMel.encoderPositions(valid).coerceIn(1, encLen)

        var (dec, state) = decoderStep(l, blank, FloatArray(2 * layers * hidden))
        val out = ArrayList<Int>()
        val frame = FloatArray(hidden)
        var t = 0
        var symbols = 0
        while (t < positions) {
            System.arraycopy(enc, t * hidden, frame, 0, hidden)
            l.ji[0].writeFloat(frame)
            l.ji[1].writeFloat(dec)
            l.joint.run(l.ji, l.jo)
            val td = l.jo[0].readInt()
            val tok = td[0]
            var dur = durations[td[1].coerceIn(0, durations.size - 1)]
            if (tok == blank) {
                t += maxOf(1, dur)
                symbols = 0
                continue
            }
            out += tok
            val s = decoderStep(l, tok, state)
            dec = s.first; state = s.second
            symbols++
            if (dur == 0 && symbols >= maxSymbols) dur = 1
            if (dur > 0) symbols = 0
            t += dur
        }
        val text = out.joinToString("") { vocab.getOrElse(it) { "" } }.replace('▁', ' ').replace(Regex("\\s+"), " ").trim()
        note("${manifest.id}: ${"%.1f".format(pcm.size / manifest.sampleRate.toFloat())} s " +
            "in ${SystemClock.elapsedRealtime() - t0} ms (encoder ${t1 - t0} ms, ${out.size} tokens)")
        scheduleUnload()
        return text
    }
}
