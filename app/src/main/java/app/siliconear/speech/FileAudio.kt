package app.siliconear.speech

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/**
 * Audio from a file (voice message, recording, video): decoded with the system codecs (opus/ogg, m4a/aac,
 * mp3, wav, flac…), channels mixed and resampled to 16 kHz mono. Reads as fast as transcription keeps up.
 * [progress] gets the processed share of the audio 0..1 (if the file states its duration).
 */
class FileAudio(
    private val context: Context,
    private val uri: Uri,
    private val progress: (Float) -> Unit = {},
) : AudioInput() {

    /** Duration in ms (from the file header), 0 = unknown. Valid after [probe]. */
    var durationMs = 0L
        private set

    enum class Problem { NoAudio, Unreadable }

    /** Reads the header: whether the file has an audio track and how long it is. null = fine. */
    fun probe(): Problem? = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            val track = audioTrack(ex) ?: return Problem.NoAudio
            val f = ex.getTrackFormat(track)
            if (f.containsKey(MediaFormat.KEY_DURATION)) durationMs = f.getLong(MediaFormat.KEY_DURATION) / 1000
            null
        } finally {
            ex.release()
        }
    }.getOrElse { Problem.Unreadable }

    private fun audioTrack(ex: MediaExtractor): Int? =
        (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }

    override fun loop(sink: Sink) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            val track = audioTrack(ex) ?: error("the file has no audio")
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            checkFormat(rate, channels)
            var float = false
            var resampler = Resampler(rate, RATE)
            val out = ShortArray(FRAME)
            var outSize = 0
            var mono = FloatArray(0)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var stop = false

            fun emit(s: Float) {
                out[outSize++] = (s * 32767f).coerceIn(-32768f, 32767f).toInt().toShort()
                if (outSize == FRAME) {
                    if (!sink.onFrame(out.copyOf())) stop = true
                    outSize = 0
                }
            }

            while (running && !stop) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        checkFormat(rate, channels)
                        resampler.flush(::emit) // the tail of audio in the previous format
                        float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        resampler = Resampler(rate, RATE)
                    }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val frames = info.size / ((if (float) 4 else 2) * channels)
                        if (mono.size < frames) mono = FloatArray(frames)
                        for (k in 0 until frames) {
                            var sum = 0f
                            repeat(channels) { sum += if (float) buf.getFloat() else buf.getShort() / 32768f }
                            mono[k] = sum / channels
                        }
                        codec.releaseOutputBuffer(o, false)
                        resampler.process(mono, frames, ::emit)
                        if (durationUs > 0) progress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            if (running && !stop) resampler.flush(::emit)
            if (outSize > 0 && running && !stop) sink.onFrame(out.copyOf(outSize))
            progress(1f)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    /** The decoder's output format comes from the file: only sensible values (like the app pipe in AudioInput). */
    private fun checkFormat(rate: Int, channels: Int) {
        require(rate in 8_000..192_000 && channels in 1..8) { "unsupported audio format ($channels channels, $rate Hz)" }
    }
}
