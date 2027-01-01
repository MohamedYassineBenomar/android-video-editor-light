package app.videoeditorlight

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

const val TAG = "Light"

/** The user pressed Cancel. */
class Stopped : Exception()

/** What came out: was it only copied, and did the sound get lost? */
class Made(val copied: Boolean, val silent: Boolean)

/** Writes the edited film as MP4 into [target]. */
fun export(film: Film, edit: Edit, target: FileDescriptor, stopped: () -> Boolean, progress: (Float) -> Unit): Made {
    val parts = edit.kept
    if (parts.isEmpty()) throw Trouble("Nothing is left of this video. Put a part back first.")
    val wanted = film.sound != null && !edit.mute
    Sink(target, film.turned, wanted).use { sink ->
        // The sound is made at the same time as the pictures.
        val sound = if (wanted) thread(name = "sound") { sound(film, parts, sink, stopped) } else null
        try {
            val copied = edit.crop == null && copyVideo(film, parts, sink, stopped, progress)
            if (!copied) encodeVideo(film, parts, edit.crop, sink, stopped, progress)
            sink.videoDone()
            sound?.join()
            sink.finish(edit.length.roundToLong())
            return Made(copied, wanted && sink.silent)
        } catch (e: Throwable) { sink.fail(e); sound?.join(); throw e }
    }
}

/** The new file. Pictures and sound arrive from two threads; it starts once both are known. */
class Sink(target: FileDescriptor, turned: Int, private val wanted: Boolean) : AutoCloseable {
    private val muxer = MediaMuxer(target, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply { setOrientationHint(turned) }
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var picture = -1
    private var voice = -1
    private var ready = !wanted
    private var started = false
    private var trouble: Throwable? = null
    private var pictureAt = 0L
    /** There was sound, but it could not be used. */
    val silent get() = voice < 0

    fun video(format: MediaFormat) = lock.withLock { picture = muxer.addTrack(format); begin() }
    /** Null: there is no sound after all. */
    fun sound(format: MediaFormat?) = lock.withLock { if (!ready) { if (format != null) voice = muxer.addTrack(format); ready = true; begin() } }
    private fun begin() { if (picture >= 0 && ready && !started) { muxer.start(); started = true; changed.signalAll() } }

    fun fail(e: Throwable) = lock.withLock { if (trouble == null) trouble = e; changed.signalAll() }
    fun check() = lock.withLock { trouble?.let { throw it }; Unit }

    fun write(isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) = lock.withLock {
        var waited = 0
        // The sound is ready much sooner. It waits for the pictures, so that the two lie next to each other in the file.
        while (trouble == null && (!started || !isVideo && info.presentationTimeUs > pictureAt + 1_000_000)) {
            if (!changed.await(1, TimeUnit.SECONDS) && ++waited > 120) throw Trouble("The phone stopped answering. Try again.")
        }
        trouble?.let { throw it }
        muxer.writeSampleData(if (isVideo) picture else voice, data, info)
        if (isVideo) { pictureAt = max(pictureAt, info.presentationTimeUs); changed.signalAll() }
    }

    fun videoDone() = lock.withLock { pictureAt = Long.MAX_VALUE / 2; changed.signalAll() }

    /** The last picture stays until [end]. */
    fun finish(end: Long) = lock.withLock {
        trouble?.let { throw it }
        if (!started) throw Trouble("Nothing could be read from this video.")
        try { muxer.writeSampleData(picture, ByteBuffer.allocateDirect(0), MediaCodec.BufferInfo().apply { set(0, 0, end, MediaCodec.BUFFER_FLAG_END_OF_STREAM) }) }
        catch (e: Exception) { Log.w(TAG, "length of the last picture", e) }
        started = false
        muxer.stop()
    }

    override fun close() { if (started) runCatching { muxer.stop() }; runCatching { muxer.release() } }
}

// ---------------------------------------------------------------- without encoding

/** Copies the stored pictures as they are, only with new times. False if that is not possible. */
private fun copyVideo(film: Film, parts: List<Part>, sink: Sink, stopped: () -> Boolean, progress: (Float) -> Unit): Boolean {
    val (source, format) = film.open("video/")!!
    try {
        fun key(time: Long): Boolean { source.seekTo(time + SAME, MediaExtractor.SEEK_TO_PREVIOUS_SYNC); return source.sampleTrackIndex >= 0 && source.sampleTime >= time - SAME }
        if (!film.copies(parts, ::key)) return false
        try { sink.video(format) } catch (e: IllegalStateException) { Log.w(TAG, "the file does not take $format", e); return false }
        var bytes = ByteBuffer.allocateDirect(1 shl 20)
        val info = MediaCodec.BufferInfo()
        val all = parts.sumOf { it.to - it.from }.toFloat()
        var base = 0.0
        var done = 0L
        for (part in parts) {
            source.seekTo(part.from + SAME, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            while (source.sampleTrackIndex >= 0) {
                if (stopped()) throw Stopped()
                val time = source.sampleTime
                val key = source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                if (time >= part.to - SAME && (!film.shuffled || key)) break
                if (time >= part.from - SAME && time < part.to - SAME) {
                    if (source.sampleSize > bytes.capacity()) bytes = ByteBuffer.allocateDirect(source.sampleSize.toInt() * 3 / 2)
                    val size = source.readSampleData(bytes, 0)
                    info.set(0, size, (base + max(0, time - part.from) / part.speed).roundToLong(), if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    sink.write(true, bytes, info)
                    progress((done + time - part.from) / all)
                }
                if (!source.advance()) break
            }
            base += part.length; done += part.to - part.from
        }
        return true
    } finally { source.release() }
}

// ---------------------------------------------------------------- with the phone's video chip

/** Shows the kept pictures to the encoder, each at its new time. */
private fun encodeVideo(film: Film, parts: List<Part>, crop: Frame?, sink: Sink, stopped: () -> Boolean, progress: (Float) -> Unit) {
    // Speeding up would give more pictures per second than anybody sees: only as many as the film has are encoded.
    val cap = max(30.0, film.rate)
    val fastest = parts.maxOf { it.speed }
    val cut = (crop ?: Frame.WHOLE).stored(film.turned)
    val encoder = Encoder(film, cut, if (fastest > 1f) cap else film.rate, fastest > 1f, sink)
    // Encoders take only some sizes. The piece becomes exactly as large as the new picture, and begins at a whole pixel: nothing is stretched or blurred.
    val piece = if (crop == null) cut else {
        val w = (encoder.width / encoder.scale / film.width).coerceAtMost(1f); val h = (encoder.height / encoder.scale / film.height).coerceAtMost(1f)
        val x = (((cut.l + cut.r - w) / 2 * film.width).roundToInt().toFloat() / film.width).coerceIn(0f, 1 - w); val y = (((cut.t + cut.b - h) / 2 * film.height).roundToInt().toFloat() / film.height).coerceIn(0f, 1 - h)
        Frame(x, y, x + w, y + h)
    }
    try {
        Gl(encoder.surface).use { gl ->
            val all = parts.sumOf { it.length }
            var base = 0.0
            var i = 0
            var last = -1L
            val matrix = FloatArray(16)
            Reader(film, gl.picture).use { reader ->
                reader.go(parts[0].from)
                while (true) {
                    if (stopped()) throw Stopped()
                    encoder.check()
                    val time = reader.next() ?: break
                    val before = i
                    while (i < parts.size && time >= parts[i].to - SAME) { base += parts[i].length; i++ }
                    if (i == parts.size) { reader.skip(); break }
                    val part = parts[i]
                    // Over a large hole it is quicker to jump, if there is a complete picture to land on.
                    if (i > before && part.from - time > 500_000 && (film.keys.isEmpty() || film.keys.any { it > time && it <= part.from + SAME })) { reader.skip(); reader.go(part.from); continue }
                    if (time < part.from - SAME) { reader.skip(); continue }
                    val at = if (last < 0) 0L else (base + max(0, time - part.from) / part.speed).roundToLong()
                    if (film.rate * part.speed > cap * 1.05 && last >= 0 && (at * cap / 1e6 + .01).toLong() <= (last * cap / 1e6 + .01).toLong() || at <= last) { reader.skip(); continue }
                    reader.show(matrix)
                    gl.draw(matrix, piece, encoder.width, encoder.height, at)
                    last = at
                    progress((at / all).toFloat().coerceIn(0f, 1f))
                }
            }
            if (last < 0) throw Trouble("There is no picture in the part you kept.")
            encoder.finish()
        }
    } finally { encoder.close() }
}

/** Decodes the film from any place, picture by picture, into [texture]. */
private class Reader(film: Film, texture: Int) : AutoCloseable {
    private val source: MediaExtractor
    private val codec: MediaCodec
    private val ear = HandlerThread("pictures").apply { start() }
    private val arrived = Semaphore(0)
    private val pictures = SurfaceTexture(texture).apply { setOnFrameAvailableListener({ arrived.release() }, Handler(ear.looper)) }
    private val surface = Surface(pictures)
    private val info = MediaCodec.BufferInfo()
    private var fed = false
    private var used = false
    private var slot = -1

    init {
        val (source, format) = film.open("video/")!!
        this.source = source
        format.setInteger(MediaFormat.KEY_ROTATION, 0)       // the new film is turned the same way, not its pictures
        if (Build.VERSION.SDK_INT >= 31) {
            format.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0)
            val transfer = if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) format.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else 0
            if (transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084)
                format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        fun ready(fast: Boolean): MediaCodec {
            val codec = MediaCodec.createDecoderByType(film.mime)
            try {
                // As fast as the chip can, not at the speed of watching.
                if (fast) { format.setInteger(MediaFormat.KEY_PRIORITY, 1); format.setInteger(MediaFormat.KEY_OPERATING_RATE, 1000) }
                else { format.removeKey(MediaFormat.KEY_PRIORITY); format.removeKey(MediaFormat.KEY_OPERATING_RATE) }
                codec.configure(format, surface, null, 0); codec.start(); return codec
            } catch (e: Exception) { codec.release(); throw e }
        }
        codec = try { try { ready(true) } catch (e: Exception) { Log.w(TAG, "the fast way is refused", e); ready(false) } }
        catch (e: Exception) { source.release(); surface.release(); pictures.release(); ear.quitSafely(); throw Trouble("This phone cannot read this kind of video (${film.mime}).") }
    }

    /** Continues from the last complete picture at or before [time]. */
    fun go(time: Long) {
        if (used) codec.flush()
        used = true; fed = false
        source.seekTo(time + SAME, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    }

    /** The time of the next picture, or null after the last. Each must be shown or skipped. */
    fun next(): Long? {
        var idle = 0
        while (true) {
            while (!fed) {
                val slot = codec.dequeueInputBuffer(0)
                if (slot < 0) break
                val size = source.readSampleData(codec.getInputBuffer(slot)!!, 0)
                if (size < 0) { codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                else { codec.queueInputBuffer(slot, 0, size, source.sampleTime, 0); source.advance() }
            }
            slot = codec.dequeueOutputBuffer(info, 10_000)
            if (slot < 0) { if (slot == MediaCodec.INFO_TRY_AGAIN_LATER && ++idle > 1500) throw Trouble("This video could not be read to the end."); continue }
            idle = 0
            val last = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0) return info.presentationTimeUs
            skip()
            if (last) return null
        }
    }

    fun skip() = codec.releaseOutputBuffer(slot, false)

    fun show(matrix: FloatArray) {
        codec.releaseOutputBuffer(slot, true)
        if (!arrived.tryAcquire(10, TimeUnit.SECONDS)) throw Trouble("The phone's video reader stopped answering. Try again.")
        pictures.updateTexImage()
        pictures.getTransformMatrix(matrix)
    }

    override fun close() { runCatching { codec.stop() }; codec.release(); surface.release(); pictures.release(); ear.quitSafely(); source.release() }
}

/** Encodes what is drawn on [surface] into the file. */
private class Encoder(film: Film, cut: Frame, rate: Double, quick: Boolean, private val sink: Sink) : MediaCodec.Callback(), AutoCloseable {
    var width = 0; private set
    var height = 0; private set
    var scale = 1f; private set
    private val codec: MediaCodec
    val surface: Surface
    private val desk = HandlerThread("encoder").apply { start() }
    private val done = CountDownLatch(1)
    @Volatile private var trouble: Throwable? = null

    init {
        val encoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }.sortedBy { if (it.isHardwareAccelerated) 0 else 1 }
        var ready: MediaCodec? = null
        // H.264 plays everywhere. The same size as the film; smaller only if this phone can read it but not write it, larger only for a tiny piece.
        search@ for (scale in floatArrayOf(1f, .75f, 2 / 3f, .5f, 1 / 3f, 2f, 4f)) for (kind in listOf(AVC, HEVC)) for (encoder in encoders) {
            if (encoder.supportedTypes.none { it.equals(kind, true) }) continue
            val can = encoder.getCapabilitiesForType(kind)
            val size = can.videoCapabilities ?: continue
            val stepW = max(2, size.widthAlignment); val stepH = max(2, size.heightAlignment)
            val w = (film.width * cut.w * scale + .01f).toInt() / stepW * stepW
            val h = (film.height * cut.h * scale + .01f).toInt() / stepH * stepH
            if (w == 0 || h == 0 || !size.isSizeSupported(w, h)) continue
            val least = w * h * rate.coerceIn(24.0, 60.0) * if (kind == HEVC) .07 else .11
            val own = film.bitrate * (if (quick) 1.5 else 1.1) * scale * scale * cut.w * cut.h * if (film.mime != AVC && kind == AVC) 1.6 else 1.0
            for (attempt in 0..1) {
                val format = MediaFormat.createVideoFormat(kind, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, size.bitrateRange.clamp(max(least, own).coerceAtMost(100e6).toInt()))
                    setInteger(MediaFormat.KEY_FRAME_RATE, rate.roundToInt().coerceIn(1, 240))
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                    val standard = if (film.video.containsKey(MediaFormat.KEY_COLOR_STANDARD)) film.video.getInteger(MediaFormat.KEY_COLOR_STANDARD) else 0
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, if (standard in listOf(MediaFormat.COLOR_STANDARD_BT601_PAL, MediaFormat.COLOR_STANDARD_BT601_NTSC)) standard else MediaFormat.COLOR_STANDARD_BT709)
                    if (attempt == 0) {                      // better, and as fast as the chip can
                        setInteger(MediaFormat.KEY_PRIORITY, 1)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, 1000)
                        can.profileLevels.filter { kind == AVC && it.profile == CodecProfileLevel.AVCProfileHigh }.maxOfOrNull { it.level }?.let {
                            setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.AVCProfileHigh); setInteger(MediaFormat.KEY_LEVEL, it)
                        }
                    }
                }
                val codec = MediaCodec.createByCodecName(encoder.name)
                try {
                    codec.setCallback(this, Handler(desk.looper))
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    ready = codec; width = w; height = h; this.scale = scale
                    Log.i(TAG, "encoder ${encoder.name} $format")
                    break@search
                } catch (e: Exception) { Log.w(TAG, "${encoder.name} refused $format", e); codec.release() }
            }
        }
        codec = ready ?: run { desk.quitSafely(); throw Trouble("This phone cannot write videos of this size.") }
        surface = codec.createInputSurface()
        codec.start()
    }

    fun check() { trouble?.let { throw it } }

    /** After the last picture: waits until everything is in the file. */
    fun finish() {
        codec.signalEndOfInputStream()
        if (!done.await(60, TimeUnit.SECONDS)) throw Trouble("The phone's video writer stopped answering. Try again.")
        check()
    }

    override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit
    override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) { trouble = e; done.countDown() }
    override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = guarded { sink.video(format) }
    override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) = guarded {
        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
            val last = info.flags
            info.flags = last and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
            sink.write(true, codec.getOutputBuffer(index)!!, info)
            info.flags = last
        }
        codec.releaseOutputBuffer(index, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done.countDown()
    }

    private fun guarded(what: () -> Unit) { if (trouble == null) try { what() } catch (e: Throwable) { trouble = e; done.countDown() } }

    override fun close() { runCatching { codec.stop() }; codec.release(); surface.release(); desk.quitSafely(); runCatching { desk.join(5000) } }

    private companion object { const val AVC = MediaFormat.MIMETYPE_VIDEO_AVC; const val HEVC = MediaFormat.MIMETYPE_VIDEO_HEVC }
}
