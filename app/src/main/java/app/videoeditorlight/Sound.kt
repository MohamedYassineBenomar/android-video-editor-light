package app.videoeditorlight

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Brings the sound of the kept parts into the file. Runs on its own thread. */
fun sound(film: Film, parts: List<Part>, sink: Sink, stopped: () -> Boolean) {
    try {
        val copy = film.sound!!.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC && parts.all { it.speed == 1f }
        if (copy) copySound(film, parts, sink, stopped) else remakeSound(film, parts, sink, stopped)
        sink.sound(null)                                     // does nothing if there was sound
    } catch (e: Stopped) { sink.fail(e) } catch (e: Throwable) {
        Log.w(TAG, "sound", e)
        // A kind of sound this phone does not know must not cost the user the film. The screen says that it is silent.
        if (sink.silent) sink.sound(null) else sink.fail(e)
    }
}

/** AAC at normal speed is copied in its packets of about 20 ms. */
private fun copySound(film: Film, parts: List<Part>, sink: Sink, stopped: () -> Boolean) {
    val (source, format) = film.open("audio/")!!
    try {
        var bytes = ByteBuffer.allocateDirect(1 shl 16)
        val info = MediaCodec.BufferInfo()
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val one = source.sampleTime; source.advance()
        val packet = if (source.sampleTime - one > 1500e6 / rate) 2048e6 / rate else 1024e6 / rate
        var written = 0.0                                    // packets follow each other without holes, so nothing drifts apart over many cuts
        var base = 0.0
        sink.sound(format)
        for (part in parts) {
            source.seekTo(max(0, part.from - 100_000), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val end = base + part.length
            while (source.sampleTrackIndex >= 0 && written < end - packet / 2) {
                if (stopped()) throw Stopped()
                val wished = base + (source.sampleTime - part.from)
                if (wished >= base + part.length) break
                if (wished >= written - packet / 2 - 50) {
                    if (wished > written + packet * 1.5) written = wished
                    if (source.sampleSize > bytes.capacity()) bytes = ByteBuffer.allocateDirect(source.sampleSize.toInt() * 2)
                    info.set(0, source.readSampleData(bytes, 0), written.roundToLong(), MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    sink.write(false, bytes, info)
                    written += packet
                }
                if (!source.advance()) break
            }
            base = end
        }
    } finally { source.release() }
}

/** Decodes the kept parts to the sample, makes them faster or slower at the same pitch, and encodes them as one piece. */
private fun remakeSound(film: Film, parts: List<Part>, sink: Sink, stopped: () -> Boolean) {
    val (source, format) = film.open("audio/")!!
    var reader: MediaCodec? = null
    var writer: Aac? = null
    try {
        reader = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        reader.configure(format, null, null, 0)
        reader.start()
        val info = MediaCodec.BufferInfo()
        val sonic = SonicAudioProcessor()
        var end = 0.0
        for ((index, part) in parts.withIndex()) {
            end += part.length
            if (index > 0) reader.flush()
            source.seekTo(max(0, part.from - 100_000), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var fed = false
            var rate = 0; var channels = 0
            var all = 0L                                     // of this part, counted in moments of sound
            var next = 0L
            var stretched = false
            fun pass(data: ShortArray) {
                if (!stretched) return writer!!.put(data)
                sonic.queueInput(ByteBuffer.allocateDirect(data.size * 2).order(ByteOrder.nativeOrder()).apply { asShortBuffer().put(data) })
                writer!!.put(shorts(sonic.output, false))
            }
            fun silence(count: Long) { var left = count; while (left > 0) { val n = min(left, 4096L).toInt(); pass(ShortArray(n * min(channels, 2))); left -= n } }
            var idle = 0
            while (true) {
                if (stopped()) throw Stopped()
                while (!fed) {
                    val slot = reader.dequeueInputBuffer(0)
                    if (slot < 0) break
                    val size = source.readSampleData(reader.getInputBuffer(slot)!!, 0)
                    if (size < 0) { reader.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                    else { reader.queueInputBuffer(slot, 0, size, source.sampleTime, 0); source.advance() }
                }
                val slot = reader.dequeueOutputBuffer(info, 10_000)
                if (slot < 0) { if (slot == MediaCodec.INFO_TRY_AGAIN_LATER && ++idle > 1500) throw Trouble("The sound could not be read to the end."); continue }
                idle = 0
                if (info.size > 0) {
                    val kind = reader.getOutputFormat(slot)
                    if (rate == 0) {
                        rate = kind.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = kind.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        all = ((part.to - part.from) * rate / 1e6).roundToLong()
                        if (writer == null) writer = Aac(if (rate in Aac.RATES) rate else 48000, min(channels, 2), sink)
                        sonic.setSpeed(part.speed)
                        sonic.setOutputSampleRateHz(writer.rate)
                        sonic.configure(AudioProcessor.AudioFormat(rate, min(channels, 2), C.ENCODING_PCM_16BIT))
                        sonic.flush(AudioProcessor.StreamMetadata.DEFAULT)
                        stretched = sonic.isActive
                        writer.limit = ((end - part.length) * writer.rate / 1e6).roundToLong(); writer.fill()   // parts without any sound before this one
                        writer.limit = (end * writer.rate / 1e6).roundToLong()
                    }
                    val data = reader.getOutputBuffer(slot)!!.apply { position(info.offset); limit(info.offset + info.size) }
                    val float = kind.containsKey(MediaFormat.KEY_PCM_ENCODING) && kind.getInteger(MediaFormat.KEY_PCM_ENCODING) == C.ENCODING_PCM_FLOAT
                    val heard = stereo(shorts(data, float), channels)
                    val wide = min(channels, 2)
                    val count = heard.size / wide
                    var start = ((info.presentationTimeUs - part.from) * rate / 1e6).roundToLong()
                    if (next > 0 && abs(start - next) < rate / 50) start = next   // times are rounded, the sound itself has no holes
                    if (start > next) { val hole = min(start, all) - next; silence(hole); next += hole }
                    val from = (next - start).coerceIn(0, count.toLong()).toInt()
                    val to = (all - start).coerceIn(from.toLong(), count.toLong()).toInt()
                    if (to > from) { pass(heard.copyOfRange(from * wide, to * wide)); next += to - from }
                }
                reader.releaseOutputBuffer(slot, false)
                if (rate > 0 && next >= all || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            if (rate > 0) {
                silence(all - next)
                if (stretched) { sonic.queueEndOfStream(); writer!!.put(shorts(sonic.output, false)) }
            }
            writer?.apply { limit = (end * this.rate / 1e6).roundToLong(); fill() }
        }
        writer?.finish()
    } finally { runCatching { reader?.stop() }; reader?.release(); writer?.close(); source.release() }
}

private fun shorts(data: ByteBuffer, float: Boolean): ShortArray {
    data.order(ByteOrder.nativeOrder())
    if (float) return data.asFloatBuffer().let { f -> ShortArray(f.remaining()) { (f.get() * 32767).roundToInt().coerceIn(-32768, 32767).toShort() } }
    return data.asShortBuffer().let { s -> ShortArray(s.remaining()).also(s::get) }
}

/** More than two channels (front left, front right, middle, bass, back left, back right) become two. */
private fun stereo(data: ShortArray, channels: Int): ShortArray {
    if (channels <= 2) return data
    return ShortArray(data.size / channels * 2) { i ->
        val at = i / 2 * channels; val side = i % 2
        var sum = data[at + side] + .7f * data[at + 2]
        if (channels >= 6) sum += .7f * data[at + 4 + side]
        (sum * .6f).roundToInt().coerceIn(-32768, 32767).toShort()
    }
}

/** Encodes plain sound into the file. */
private class Aac(val rate: Int, private val channels: Int, private val sink: Sink) : AutoCloseable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val info = MediaCodec.BufferInfo()
    private var count = 0L
    /** Android's AAC encoder puts this much silence before the sound. It is taken away again, or the sound would be 43 ms late. */
    private val late = 2048L
    /** Nothing is taken beyond this moment. */
    var limit = Long.MAX_VALUE

    init {
        codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, if (rate < 32000) 64_000 * channels else 96_000 * channels)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun put(data: ShortArray) {
        var at = 0
        val all = min((data.size / channels).toLong(), limit - count).coerceAtLeast(0).toInt() * channels
        while (at < all) at += feed(0) { room -> min(room.remaining() / channels * channels, all - at).also { room.put(data, at, it) } }
    }

    /** Silence up to the limit, so that the sound never runs ahead of the pictures. */
    fun fill() { while (count < limit) put(ShortArray(min(limit - count, 4096L).toInt() * channels)) }

    fun finish() {
        limit = count + late; fill()
        feed(MediaCodec.BUFFER_FLAG_END_OF_STREAM) { 0 }
        var tries = 0
        while (!drain(10_000)) if (++tries > 1500) throw Trouble("The phone's sound writer stopped answering. Try again.")
    }

    private fun feed(flags: Int, take: (java.nio.ShortBuffer) -> Int): Int {
        var tries = 0
        while (true) {
            drain(0)
            val slot = codec.dequeueInputBuffer(10_000)
            if (slot < 0) { if (++tries > 1500) throw Trouble("The phone's sound writer stopped answering. Try again."); continue }
            val taken = take(codec.getInputBuffer(slot)!!.order(ByteOrder.nativeOrder()).asShortBuffer())
            codec.queueInputBuffer(slot, 0, taken * 2, count * 1_000_000 / rate, flags)
            count += taken / channels
            return taken
        }
    }

    /** True after the last packet. */
    private fun drain(wait: Long): Boolean {
        while (true) {
            val slot = codec.dequeueOutputBuffer(info, wait)
            if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { Log.i(TAG, "sound ${codec.outputFormat}"); sink.sound(codec.outputFormat); continue }
            if (slot < 0) return false
            val last = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            info.presentationTimeUs -= late * 1_000_000 / rate
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.presentationTimeUs > -1000) {
                info.presentationTimeUs = max(0, info.presentationTimeUs)
                info.flags = MediaCodec.BUFFER_FLAG_KEY_FRAME
                sink.write(false, codec.getOutputBuffer(slot)!!, info)
            }
            codec.releaseOutputBuffer(slot, false)
            if (last) return true
        }
    }

    override fun close() { runCatching { codec.stop() }; codec.release() }

    companion object { val RATES = setOf(8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000) }
}
