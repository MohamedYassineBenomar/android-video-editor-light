package app.videoeditorlight

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlin.math.abs

/** A reason to stop that can be shown as it is. */
class Trouble(message: String) : Exception(message)

/** Two moments this close are the same moment: every program rounds them in its own way. */
const val SAME = 1500L

/** A film on the phone. Width and height are those of the stored picture, before it is [turned] upright. */
class Film(private val context: Context, val uri: Uri) {
    val video: MediaFormat
    val sound: MediaFormat?
    val mime: String
    val width: Int
    val height: Int
    val turned: Int
    val micros: Long
    val bitrate: Int
    val name: String
    /** Pictures per second. */
    val rate: Double
    val first: Long
    /** Are the pictures stored in another order than they are shown? */
    val shuffled: Boolean
    /** The moments with a complete picture, where a copy can begin. Found by [findKeys]. */
    @Volatile var keys = LongArray(0); private set

    val upright get() = turned % 180 == 0
    val shape get() = if (upright) width.toFloat() / height else height.toFloat() / width

    init {
        val (source, format) = open("video/") ?: throw Trouble("There is no video in this file.")
        try {
            val times = ArrayList<Long>()
            while (times.size < 90 && source.sampleTrackIndex >= 0) { times += source.sampleTime; if (!source.advance()) break }
            if (times.size < 2) throw Trouble("This video is too short.")
            first = times.min()
            rate = ((times.size - 1) * 1e6 / (times.max() - first).coerceAtLeast(1)).coerceIn(1.0, 960.0)
            shuffled = times.zipWithNext().any { (a, b) -> b < a }
        } finally { source.release() }
        video = format
        mime = format.getString(MediaFormat.KEY_MIME)!!
        width = format.getInteger(MediaFormat.KEY_WIDTH)
        height = format.getInteger(MediaFormat.KEY_HEIGHT)
        sound = open("audio/")?.let { (source, format) -> source.release(); format }
        val about = MediaMetadataRetriever()
        try {
            context.contentResolver.openFileDescriptor(uri, "r")!!.use { about.setDataSource(it.fileDescriptor) }
            fun number(key: Int) = about.extractMetadata(key)?.toLongOrNull() ?: 0
            turned = (number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt() % 360 + 360) % 360
            micros = number(MediaMetadataRetriever.METADATA_KEY_DURATION) * 1000
            bitrate = number(MediaMetadataRetriever.METADATA_KEY_BITRATE).toInt()
        } finally { about.release() }
        if (micros <= 0) throw Trouble("This video has no length. It may be damaged.")
        name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()?.substringBeforeLast('.')?.take(80)
            ?.takeIf { it.isNotBlank() && !it.all(Char::isDigit) }   // Android's video picker gives just a number
            ?: java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date())
    }

    /** The first track of this kind ("video/" or "audio/"), ready to be read. */
    fun open(kind: String): Pair<MediaExtractor, MediaFormat>? {
        val source = MediaExtractor()
        try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")!!.use { source.setDataSource(it) }
            for (i in 0 until source.trackCount) {
                val format = source.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith(kind) == true) { source.selectTrack(i); return source to format }
            }
        } catch (e: Exception) { source.release(); throw e }
        source.release()
        return null
    }

    fun findKeys() {
        val (source, _) = open("video/") ?: return
        val found = ArrayList<Long>()
        try {
            source.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            while (found.size < 5000) {
                val at = source.sampleTime
                if (source.sampleTrackIndex < 0 || found.isNotEmpty() && at <= found.last()) break
                found += at
                source.seekTo(at + 2000, MediaExtractor.SEEK_TO_NEXT_SYNC)
            }
        } finally { source.release() }
        keys = found.toLongArray()
    }

    fun nearestKey(time: Long): Long? = keys.minByOrNull { abs(it - time) }
    fun isKey(time: Long) = nearestKey(time)?.let { abs(it - time) <= SAME } == true

    /**
     * Can these parts be copied as they are, without encoding a single picture again? That takes no time and loses nothing.
     * Each must begin with a complete picture, and the new film must not ask for more pictures per second than phones can play.
     */
    fun copies(parts: List<Part>, key: (Long) -> Boolean = ::isKey) =
        (mime == MediaFormat.MIMETYPE_VIDEO_AVC || mime == MediaFormat.MIMETYPE_VIDEO_HEVC) && parts.all {
            (it.speed <= 1f || rate * it.speed <= 62 && width * height <= 1920 * 1088)
                && (it.from <= first + SAME || key(it.from))
                && (!shuffled || it.to >= micros || key(it.to))
        }
}
