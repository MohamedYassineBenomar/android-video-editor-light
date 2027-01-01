package app.videoeditorlight

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

const val INK = 0xFF0F1316.toInt()
const val BLACK = 0xFF000000.toInt()
const val PANEL = 0xFF1C2329.toInt()
const val WHITE = 0xFFF2F4F5.toInt()
const val GREY = 0xFF94A1AB.toInt()
const val ACCENT = 0xFF4ADEB0.toInt()
const val YELLOW = 0xFFFFD54A.toInt()
const val RED = 0xFFFF6B6B.toInt()
val BOLD: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
private const val NONE = -1L
private val SPEEDS = floatArrayOf(.1f, .25f, .5f, 1f, 1.5f, 2f, 3f)
private val SHAPES = listOf("Free" to null, "9:16" to 9 / 16f, "4:5" to 4 / 5f, "1:1" to 1f, "16:9" to 16 / 9f)

/** Cutting, choosing the piece of the picture that stays, or only looking. */
private enum class Mode { Edit, Crop, Full }

/** What lies on the table. Stays while the app is alive, also when the screen is closed. */
private object Desk {
    var film: Film? = null
    var edit: Edit? = null
    val before = ArrayDeque<Edit>()
    var at = 0L
    var selected = 0
    var mark = -1L                                           // the last cut
    var thumbs: Array<Bitmap?> = emptyArray()
    var turn = 0                                             // counts the films, so that a slow thread does not disturb the next one
}

class MainActivity : Activity() {
    private lateinit var welcome: View
    private lateinit var editor: View
    private lateinit var message: TextView
    private lateinit var screen: Screen
    private lateinit var timeline: Timeline
    private lateinit var clockText: TextView
    private lateinit var note: TextView
    private lateinit var playButton: ImageView
    private lateinit var undoButton: View
    private lateinit var removeTool: TextView
    private lateinit var muteTool: TextView
    private lateinit var saveButton: TextView
    private lateinit var actions: View
    private lateinit var working: View
    private lateinit var bar: ProgressBar
    private lateinit var percent: TextView
    private lateinit var root: View
    private lateinit var cropTool: TextView
    private lateinit var speeds: View
    private lateinit var shapes: View
    private lateinit var toolRow: View
    private lateinit var cropActions: View
    private lateinit var fullButton: View
    private lateinit var cover: View                         // what lies over the full picture while it stands still
    private lateinit var fullClock: TextView
    private lateinit var fullPlay: ImageView
    private lateinit var fullBar: SeekBar
    private val around = ArrayList<View>()                   // everything but the picture
    private val shapeChips = ArrayList<TextView>()
    private var mode = Mode.Edit
    private val back: Any? by lazy { if (Build.VERSION.SDK_INT >= 33) OnBackInvokedCallback { show(Mode.Edit) } else null }
    private val chips = ArrayList<TextView>()
    private val tools = ArrayList<View>()
    private var player: ExoPlayer? = null
    private var shown = false
    private var stepped = NONE                               // the picture that was left by a step
    @Volatile private var picture = -1L                      // the time of the picture on the screen
    private val dp by lazy { resources.displayMetrics.density }
    private fun dp(n: Int) = (n * dp).roundToInt()

    // ---------------------------------------------------------------- comings and goings

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(build())
        if (state == null) receive(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); receive(intent) }

    override fun onStart() {
        super.onStart()
        shown = true
        Work.changed = ::refresh
        start(); refresh()
        Choreographer.getInstance().postFrameCallback(tick)
    }

    override fun onStop() {
        shown = false
        Work.changed = null
        player?.release(); player = null
        super.onStop()
    }

    private fun receive(intent: Intent?) {
        @Suppress("DEPRECATION") val uri = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data
            else -> null
        } ?: return
        open(uri)
    }

    private fun choose() {
        if (Work.busy) return
        val intent = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("video/*")
        else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*")
        try { @Suppress("DEPRECATION") startActivityForResult(intent, 1) }
        catch (e: Exception) { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), 1) }
    }

    @Deprecated("") override fun onActivityResult(request: Int, result: Int, data: Intent?) { if (result == RESULT_OK) data?.data?.let(::open) }

    private fun open(uri: Uri) {
        if (Work.busy) return toast("Your last video is still being saved.")
        val turn = ++Desk.turn
        message.text = "Opening…"; message.setTextColor(GREY)
        val app = applicationContext
        thread(name = "open") {
            try {
                val film = Film(app, uri)
                runOnUiThread { if (turn == Desk.turn) lay(film) }
                film.findKeys()
                runOnUiThread { if (turn == Desk.turn) refresh() }
            } catch (e: Exception) {
                Log.w(TAG, "open", e)
                val reason = (e as? Trouble)?.message ?: "This video could not be opened."
                runOnUiThread { if (turn == Desk.turn && !isDestroyed) { message.text = reason; message.setTextColor(RED); if (Desk.film != null) toast(reason) } }
            }
        }
    }

    private fun lay(film: Film) {
        Desk.film = film; Desk.edit = Edit(film.micros); Desk.before.clear(); Desk.at = 0; Desk.selected = 0; Desk.mark = -1; Desk.thumbs = emptyArray()
        Work.forget()
        player?.release(); player = null
        if (isDestroyed) return
        show(Mode.Edit)
        start(); refresh()
        timeline.post { thumbs(film) }
    }

    /** Small pictures for the strip, one by one. */
    private fun thumbs(film: Film) {
        val turn = Desk.turn
        val count = timeline.slots(film.shape)
        val high = timeline.thumbHeight
        val all = arrayOfNulls<Bitmap>(count)
        Desk.thumbs = all; timeline.thumbs = all
        thread(name = "thumbs") {
            val source = MediaMetadataRetriever()
            try {
                contentResolver.openFileDescriptor(film.uri, "r")!!.use { source.setDataSource(it.fileDescriptor) }
                for (i in 0 until count) {
                    if (turn != Desk.turn) break
                    all[i] = source.getScaledFrameAtTime((i + .5).times(film.micros / count).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, (high * film.shape).roundToInt().coerceAtLeast(2), high)
                    timeline.postInvalidate()
                }
            } catch (e: Exception) { Log.w(TAG, "thumbs", e) } finally { source.release() }
        }
    }

    // ---------------------------------------------------------------- the preview

    private fun start() {
        val film = Desk.film ?: return
        if (!shown || player != null) return
        val renderers = RenderersFactory { handler, video, audio, _, _ -> arrayOf<Renderer>(
            MediaCodecVideoRenderer(this, MediaCodecSelector.DEFAULT, 5000, true, handler, video, 50),
            MediaCodecAudioRenderer(this, MediaCodecSelector.DEFAULT, handler, audio)) }
        val files = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(this), ExtractorsFactory { arrayOf<Extractor>(
            Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED), FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED), MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED)) })
        // The film lies on the phone: a few seconds ready in memory are plenty.
        val light = DefaultLoadControl.Builder().setBufferDurationsMs(2000, 5000, 100, 200).setTargetBufferBytes(6 shl 20).setPrioritizeTimeOverSizeThresholds(false).build()
        player = ExoPlayer.Builder(this, renderers, files).setLoadControl(light).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setVideoFrameMetadataListener { time, _, _, _ -> picture = time }
            setVideoSurfaceView(screen.surface)
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { Log.w(TAG, "preview", error); note.text = "This phone cannot show a preview of this video." }
            })
            setMediaItem(MediaItem.fromUri(film.uri), Desk.at / 1000)
            prepare()
        }
        screen.shape = film.shape
    }

    private val playing get() = player?.let { it.playWhenReady && it.playbackState != Player.STATE_ENDED } == true

    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) { if (shown) { follow(); Choreographer.getInstance().postFrameCallback(this) } }
    }

    /** While it plays: jumps over what is left out, and takes the speed of each part. */
    private fun follow() {
        val p = player ?: return
        val edit = Desk.edit ?: return
        if (playing) {
            Desk.at = (p.currentPosition * 1000).coerceAtMost(edit.parts.last().to)
            val i = edit.at(Desk.at)
            val part = edit.parts[i]
            if (part.off) {
                val next = edit.parts.drop(i).firstOrNull { !it.off }
                if (next != null) { Desk.at = next.from; p.seekTo(next.from / 1000) } else p.pause()
            } else if (p.playbackParameters.speed != part.speed) p.playbackParameters = PlaybackParameters(part.speed)
            select(i)
        } else if (p.playWhenReady) p.pause()                // the end
        else if (stepped != NONE && picture != stepped) { stepped = NONE; Desk.at = picture }   // the next picture has come: say its own time
        val image = if (playing) R.drawable.ic_pause else R.drawable.ic_play
        if (playButton.tag != image) { playButton.tag = image; for (b in listOf(playButton, fullPlay)) { b.setImageResource(image); b.contentDescription = if (playing) "Pause" else "Play" } }
        val covered = if (mode == Mode.Full && !playing) View.VISIBLE else View.GONE
        if (cover.visibility != covered) cover.visibility = covered
        place()
    }

    private fun place() {
        timeline.at = Desk.at; timeline.selected = Desk.selected
        val text = "${clock(Desk.at)} / ${clock(Desk.film?.micros ?: 0)}"
        if (clockText.text != text) { clockText.text = text; fullClock.text = text }
        if (mode == Mode.Full && !fullBar.isPressed) fullBar.progress = (Desk.at / 1000).toInt()
    }

    private fun toggle() {
        val p = player ?: return
        val edit = Desk.edit ?: return
        if (Work.busy) return
        stepped = NONE
        if (playing) { p.pause(); return }
        if (p.playbackState == Player.STATE_ENDED || edit.parts.none { !it.off && it.to > Desk.at + 100_000 }) seek(edit.kept.firstOrNull()?.from ?: return)
        p.play()
    }

    private fun seek(time: Long) { Desk.at = time.coerceIn(0, Desk.film?.micros ?: 0); player?.seekTo(Desk.at / 1000) }

    /** The user looks for a moment. */
    private fun scrub(time: Long, done: Boolean) {
        if (Work.busy) return
        stepped = NONE
        player?.apply { if (playWhenReady) pause(); if (isScrubbingModeEnabled == done) setScrubbingModeEnabled(!done) }
        seek(time)
        Desk.edit?.let { select(it.at(Desk.at)) }
        place()
    }

    private fun step(pictures: Int) {
        val film = Desk.film ?: return
        player?.pause()
        val now = moment()
        scrub(if (pictures > 0) now + 1000 else now - (1.5e6 / film.rate).toLong(), true)
        stepped = now
    }

    /** The exact time of the picture on the screen. */
    private fun moment() = picture.takeIf { it >= 0 && abs(it - Desk.at) < 400_000 } ?: Desk.at

    // ---------------------------------------------------------------- the edits

    private fun select(i: Int) { if (Desk.selected != i) { Desk.selected = i; refresh() } }

    private fun change(new: Edit) {
        val old = Desk.edit ?: return
        if (new == old || Work.busy) return
        Desk.before.addLast(old); if (Desk.before.size > 100) Desk.before.removeFirst()
        Desk.edit = new
        Desk.selected = Desk.selected.coerceIn(0, new.parts.size - 1)
        Work.forget(); refresh()
    }

    private fun split() {
        val film = Desk.film ?: return
        val edit = Desk.edit ?: return
        player?.pause()
        val time = moment()
        val new = edit.split(time, (.9e6 / film.rate).toLong().coerceAtMost(40_000)) ?: return toast("Slide the strip to where you want to cut first.")
        val i = new.parts.indexOfFirst { it.from == time }
        // After a second cut the piece between the two is the one meant.
        Desk.selected = if (new.parts[i - 1].from == Desk.mark) i - 1 else i
        Desk.mark = time; Desk.at = time
        change(new)
    }

    private fun remove() {
        val edit = Desk.edit ?: return
        val part = edit.parts[Desk.selected]
        if (!part.off && edit.parts.count { !it.off } == 1) return toast(if (edit.parts.size == 1) "Cut first, then remove a part." else "This is the last part that is left.")
        player?.pause()
        change(edit.change(Desk.selected) { it.copy(off = !it.off) }); Desk.mark = -1
    }

    private fun speed(value: Float) { Desk.edit?.let { change(it.change(Desk.selected) { p -> p.copy(speed = value, off = false) }) } }
    private fun mute() { Desk.edit?.let { change(it.copy(mute = !it.mute)) } }

    private fun crop() {
        val edit = Desk.edit ?: return
        player?.pause()
        screen.ratio = null
        screen.draft = edit.crop ?: Frame.WHOLE
        show(Mode.Crop)
    }

    private fun cropped() {
        val draft = screen.draft ?: return
        show(Mode.Edit)
        Desk.edit?.let { change(it.copy(crop = draft.takeUnless { f -> f.whole })) }
    }

    private fun shape(wished: Float?) {
        val film = Desk.film ?: return
        screen.ratio = wished?.let { it / film.shape }
        screen.ratio?.let { screen.draft = Frame.of(it) }
        refresh()
    }

    // ---------------------------------------------------------------- the three ways to look at it

    private fun show(new: Mode) {
        if (new == mode) return
        val old = mode
        mode = new
        if (new != Mode.Crop) screen.draft = null
        around.forEach { it.visibility = if (new == Mode.Full) View.GONE else View.VISIBLE }
        speeds.visibility = if (new == Mode.Crop) View.INVISIBLE else View.VISIBLE
        shapes.visibility = if (new == Mode.Crop) View.VISIBLE else View.INVISIBLE
        toolRow.visibility = if (new == Mode.Crop) View.INVISIBLE else View.VISIBLE
        fullButton.visibility = if (new == Mode.Edit) View.VISIBLE else View.GONE
        if (new == Mode.Full || old == Mode.Full) {
            val full = new == Mode.Full
            fullBar.max = ((Desk.film?.micros ?: 0) / 1000).toInt()
            root.setBackgroundColor(if (full) BLACK else INK)
            // A wide film lies down, so that it gets the whole screen.
            requestedOrientation = if (full && screen.seenShape > 1.05f) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            bars(!full)
        }
        if (Build.VERSION.SDK_INT >= 33) (back as OnBackInvokedCallback).let {
            if (old == Mode.Edit) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            else if (new == Mode.Edit) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
        }
        refresh()
    }

    /** Android's own bars at the top and bottom. */
    private fun bars(visible: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) show(WindowInsets.Type.systemBars()) else hide(WindowInsets.Type.systemBars())
        } else @Suppress("DEPRECATION") {
            val always = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            window.decorView.systemUiVisibility = if (visible) always else always or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    @Deprecated("") override fun onBackPressed() { if (mode != Mode.Edit) show(Mode.Edit) else @Suppress("DEPRECATION") super.onBackPressed() }

    private fun undo() {
        if (Work.busy) return
        Desk.edit = Desk.before.removeLastOrNull() ?: return
        Desk.selected = Desk.edit!!.at(Desk.at); Desk.mark = -1
        Work.forget(); refresh()
    }

    private fun save(then: Then) {
        val film = Desk.film ?: return
        val edit = Desk.edit ?: return
        player?.pause()
        Work.start(this, film, edit, then)
    }

    // ---------------------------------------------------------------- what the screen says

    private fun refresh() {
        val film = Desk.film
        val edit = Desk.edit
        welcome.visibility = if (film == null) View.VISIBLE else View.GONE
        editor.visibility = if (film == null) View.GONE else View.VISIBLE
        if (film == null || edit == null) return
        timeline.film = film; if (!timeline.pulling) timeline.edit = edit; timeline.thumbs = Desk.thumbs
        place()
        player?.volume = if (edit.mute) 0f else 1f
        val part = edit.parts[Desk.selected]
        chips.forEachIndexed { i, chip ->
            val on = part.speed == SPEEDS[i] && !part.off
            chip.background = pill(if (on) ACCENT else PANEL, 10); chip.setTextColor(if (on) INK else WHITE); chip.isSelected = on
        }
        look(removeTool, if (part.off) R.drawable.ic_back else R.drawable.ic_bin, if (part.off) "Put back" else "Remove")
        muteTool.visibility = if (film.sound == null) View.GONE else View.VISIBLE
        look(muteTool, if (edit.mute) R.drawable.ic_mute else R.drawable.ic_sound, if (edit.mute) "No sound" else "Sound")
        look(cropTool, R.drawable.ic_crop, if (edit.crop == null) "Crop" else "Cropped")
        screen.crop = edit.crop ?: Frame.WHOLE
        shapeChips.forEachIndexed { i, chip ->
            val on = SHAPES[i].second?.let { it / film.shape } == screen.ratio
            chip.background = pill(if (on) ACCENT else PANEL, 10); chip.setTextColor(if (on) INK else WHITE); chip.isSelected = on
        }
        undoButton.alpha = if (Desk.before.isEmpty()) .3f else 1f

        val state = Work.state
        val busy = state is State.Working
        actions.visibility = if (busy || mode == Mode.Crop) View.GONE else View.VISIBLE
        cropActions.visibility = if (mode == Mode.Crop) View.VISIBLE else View.GONE
        working.visibility = if (busy) View.VISIBLE else View.GONE
        timeline.isEnabled = !busy
        tools.forEach { it.isEnabled = !busy; if (it !== undoButton) it.alpha = if (busy) .4f else 1f }
        if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val quick = edit.crop == null && film.keys.isNotEmpty() && film.copies(edit.kept)
        // While the video chip encodes, the preview lets go of it.
        player?.apply { if (busy && !quick) { if (playbackState != Player.STATE_IDLE) stop() } else if (playbackState == Player.STATE_IDLE && playerError == null) prepare() }
        saveButton.text = if (quick) "Save ⚡" else "Save"
        note.setTextColor(GREY)
        when (state) {
            is State.Working -> { bar.progress = (state.share * 1000).toInt(); percent.text = "Saving ${(state.share * 100).toInt()}%" }
            is State.Failed -> { note.text = state.reason; note.setTextColor(RED) }
            is State.Done -> {
                note.text = "Saved in your gallery in ${String.format(Locale.ROOT, "%.1f", state.millis / 1000.0)} s" + if (state.silent) ", without its sound" else ""
                note.setTextColor(ACCENT)
                val then = state.then
                if (then != Then.Nothing && shown) {
                    state.then = Then.Nothing
                    if (then == Then.Story) story(state.uri)?.let(::toast) else share(state.uri)
                }
            }
            State.Idle -> note.text = if (Desk.before.isEmpty() && edit.parts.size == 1) "Slide on the picture to find the exact spot"
                else "New length ${clock(edit.length.toLong())}" + (edit.crop?.let { "  ·  ${size(film, it)}" } ?: "") + if (quick) "  ·  ⚡ saves at once" else ""
        }
        if (mode == Mode.Crop && !busy) { frameNote(); note.setTextColor(GREY) }
    }

    private fun frameNote() { note.text = "Pull the frame, or tap a shape  ·  ${size(Desk.film ?: return, screen.draft ?: return)}" }

    private fun size(film: Film, f: Frame): String {
        val (w, h) = if (film.upright) film.width to film.height else film.height to film.width
        return "${(w * f.w / 2).roundToInt() * 2}×${(h * f.h / 2).roundToInt() * 2}"
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    // ---------------------------------------------------------------- how it is built

    private fun pill(color: Int, round: Int) = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), GradientDrawable().apply { setColor(color); cornerRadius = round * dp }, null)

    private fun look(view: TextView, icon: Int, text: String) {
        if (view.text == text && view.tag == icon) return
        view.tag = icon; view.text = text
        view.setCompoundDrawables(null, getDrawable(icon)!!.mutate().apply { setBounds(0, 0, dp(22), dp(22)); setTint(WHITE) }, null, null)
    }

    private fun label(text: String, size: Float, color: Int = WHITE, font: Typeface = Typeface.DEFAULT) = TextView(this).apply { this.text = text; textSize = size; setTextColor(color); typeface = font; gravity = Gravity.CENTER }

    private fun tool(icon: Int, text: String, what: () -> Unit) = label("", 12.5f).apply {
        look(this, icon, text); compoundDrawablePadding = dp(4); setPadding(0, dp(9), 0, dp(7)); background = pill(PANEL, 12); maxLines = 1
        setOnClickListener { what() }; tools += this
    }

    private fun button(icon: Int, text: String, what: () -> Unit) = ImageView(this).apply {
        setImageResource(icon); contentDescription = text; scaleType = ImageView.ScaleType.CENTER; background = pill(0, 24); setOnClickListener { what() }; tools += this
    }

    private fun row(vararg views: Pair<View, Float>, high: Int, gap: Int = 8) = LinearLayout(this).apply {
        views.forEachIndexed { i, (view, weight) -> addView(view, LinearLayout.LayoutParams(if (weight > 0) 0 else dp(high), dp(high), weight).apply { if (i > 0) leftMargin = dp(gap) }) }
    }

    private fun build(): View {
        window.statusBarColor = 0; window.navigationBarColor = 0
        @Suppress("DEPRECATION") window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        welcome = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(28), 0, dp(28), 0)
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_mark) }, LinearLayout.LayoutParams(dp(170), dp(130)))
            addView(label("Video Editor Light", 26f, font = BOLD))
            addView(label("Cut, speed up, slow down, save.", 15f, GREY).apply { setPadding(0, dp(8), 0, dp(30)) })
            addView(label("Choose a video", 17f, INK, BOLD).apply { background = pill(ACCENT, 16); setOnClickListener { choose() } }, LinearLayout.LayoutParams(-1, dp(56)))
            message = label("", 14f, GREY).apply { setPadding(0, dp(18), 0, 0); minLines = 2 }
            addView(message)
        }

        screen = Screen(this)
        timeline = Timeline(this).apply {
            onScrub = ::scrub
            onPull = { edit, time, done ->
                val old = Desk.edit!!
                player?.apply { if (playWhenReady) pause(); if (isScrubbingModeEnabled == done) setScrubbingModeEnabled(!done) }
                seek(time); this@MainActivity.place(); Desk.mark = -1
                if (done) { Desk.selected = edit.at(time); if (edit == old) refresh() else change(edit) }
                else note.text = "${clock(time)}  ·  new length ${clock(edit.length.toLong())}"
            }
        }
        clockText = label("", 14f, font = Typeface.MONOSPACE)
        note = label("", 13f, GREY).apply { maxLines = 2 }
        playButton = button(R.drawable.ic_play, "Play") { toggle() }.apply { background = pill(PANEL, 24) }
        undoButton = button(R.drawable.ic_back, "Undo") { undo() }
        removeTool = tool(R.drawable.ic_bin, "Remove") { remove() }
        muteTool = tool(R.drawable.ic_sound, "Sound") { mute() }
        cropTool = tool(R.drawable.ic_crop, "Crop") { crop() }
        fullButton = button(R.drawable.ic_full, "Full screen") { show(Mode.Full) }.apply { background = pill(0x99000000.toInt(), 22) }
        fullClock = label("", 14f, font = Typeface.MONOSPACE)
        fullPlay = ImageView(this).apply { setImageResource(R.drawable.ic_play); contentDescription = "Play"; scaleType = ImageView.ScaleType.CENTER; scaleX = 1.3f; scaleY = 1.3f; background = pill(0x99000000.toInt(), 36); setOnClickListener { toggle() } }
        fullBar = SeekBar(this).apply {
            progressTintList = ColorStateList.valueOf(ACCENT); thumbTintList = ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, byUser: Boolean) { if (byUser) scrub(value * 1000L, false) }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = scrub(bar.progress * 1000L, true)
            })
        }
        cover = FrameLayout(this).apply {
            visibility = View.GONE
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_close); contentDescription = "Back to editing"; scaleType = ImageView.ScaleType.CENTER; background = pill(0x99000000.toInt(), 24); setOnClickListener { show(Mode.Edit) } },
                FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.START).apply { setMargins(dp(12), dp(12), 0, 0) })
            addView(fullPlay, FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), 0, dp(6), 0); background = pill(0x99000000.toInt(), 24)
                addView(fullClock); addView(fullBar, LinearLayout.LayoutParams(0, dp(48), 1f))
            }, FrameLayout.LayoutParams(-1, dp(48), Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(16)) })
        }
        SHAPES.forEach { (name, value) -> shapeChips += label(name, 14f, font = BOLD).apply { setOnClickListener { shape(value) } } }
        cropActions = row(label("Cancel", 15f, font = BOLD).apply { background = pill(PANEL, 14); setOnClickListener { show(Mode.Edit) } } to 1f,
            label("Done", 15f, INK, BOLD).apply { background = pill(ACCENT, 14); setOnClickListener { cropped() } } to 1.5f, high = 52).apply { visibility = View.GONE }
        saveButton = label("Save", 15f, INK, BOLD).apply { background = pill(ACCENT, 14); setOnClickListener { save(Then.Nothing) } }
        val story = label("Instagram Story", 15f, WHITE, BOLD).apply {
            background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF7638FA.toInt(), 0xFFD300C5.toInt(), 0xFFFF5A36.toInt())).apply { cornerRadius = 14 * dp }, null)
            setOnClickListener { save(Then.Story) }
        }
        val share = button(R.drawable.ic_share, "Share") { save(Then.Share) }.apply { background = pill(PANEL, 14) }
        actions = row(saveButton to 1f, story to 1.5f, share to 0f, high = 52)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progressTintList = ColorStateList.valueOf(ACCENT) }
        percent = label("Saving", 15f, font = BOLD)
        working = FrameLayout(this).apply {
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; addView(percent); addView(bar, LinearLayout.LayoutParams(-1, dp(14))) }, FrameLayout.LayoutParams(-1, -1).apply { rightMargin = dp(100) })
            addView(label("Cancel", 15f, font = BOLD).apply { background = pill(PANEL, 14); setOnClickListener { Work.stop = true } }, FrameLayout.LayoutParams(dp(88), -1, Gravity.END))
        }
        SPEEDS.forEach { s -> chips += label(times(s), 14f, font = BOLD).apply { contentDescription = "Speed ${times(s)}"; setOnClickListener { speed(s) }; tools += this } }

        editor = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inside = dp(14)
            fun put(view: View, high: Int, top: Int = 0) { around += view; addView(view, LinearLayout.LayoutParams(-1, high).apply { leftMargin = inside; rightMargin = inside; topMargin = dp(top) }) }
            put(FrameLayout(context).apply {
                addView(label("New video", 15f, font = BOLD).apply { setPadding(dp(14), 0, dp(14), 0); background = pill(PANEL, 20); setOnClickListener { choose() }; tools += this }, FrameLayout.LayoutParams(-2, dp(40), Gravity.CENTER_VERTICAL))
                addView(undoButton, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
            }, dp(52))
            addView(FrameLayout(context).apply {
                addView(screen, FrameLayout.LayoutParams(-1, -1))
                addView(fullButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(14), dp(8)) })
                addView(cover, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
            put(FrameLayout(context).apply {
                addView(clockText, FrameLayout.LayoutParams(-2, -1, Gravity.START))
                addView(row(button(R.drawable.ic_prev, "One picture back") { step(-1) } to 0f, playButton to 0f, button(R.drawable.ic_next, "One picture on") { step(1) } to 0f, high = 44, gap = 4), FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
            }, dp(52))
            around += timeline; addView(timeline, LinearLayout.LayoutParams(-1, -2))
            put(note, dp(36))
            speeds = row(*chips.map { it to 1f }.toTypedArray(), high = 40, gap = 5)
            shapes = row(*shapeChips.map { it to 1f }.toTypedArray(), high = 40, gap = 5).apply { visibility = View.INVISIBLE }
            put(FrameLayout(context).apply { addView(speeds); addView(shapes) }, -2, 2)
            toolRow = row(tool(R.drawable.ic_cut, "Cut here") { split() } to 1f, removeTool to 1f, cropTool to 1f, muteTool to 1f, high = 62)
            put(FrameLayout(context).apply { addView(toolRow) }, -2, 8)
            put(FrameLayout(context).apply { addView(actions); addView(cropActions); addView(working, FrameLayout.LayoutParams(-1, -1)) }, dp(52), 10)
            put(View(context), dp(10))
        }
        root = FrameLayout(this).apply {
            setBackgroundColor(INK)
            addView(welcome); addView(editor)
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).let { view.setPadding(it.left, it.top, it.right, it.bottom) }
                else @Suppress("DEPRECATION") view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                insets
            }
        }
        return root
    }

    /** The picture. A tap plays or stops; sliding over it goes picture by picture, far finer than on the strip. While cropping it carries the frame. */
    inner class Screen(context: Context) : ViewGroup(context) {
        val surface = SurfaceView(context)
        var shape = 1f; set(value) { if (field != value) { field = value; requestLayout() } }
        /** The piece that stays. Only this is shown. */
        var crop = Frame.WHOLE; set(value) { if (field != value) { field = value; requestLayout() } }
        /** While cropping: the piece as it would become, over the whole picture. */
        var draft: Frame? = null; set(value) { val other = (field == null) != (value == null); field = value; if (other) requestLayout(); invalidate() }
        /** Width by height of the frame, in shares of the picture, or null if it is free. */
        var ratio: Float? = null
        val seenShape get() = shape * crop.w / crop.h

        private val place = RectF()                          // where the shown piece lies
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var from = -1L
        private var held: Frame? = null
        private var sideX = 0
        private var sideY = 0

        init { addView(surface); contentDescription = "Picture"; setWillNotDraw(false) }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val seen = if (draft != null) Frame.WHOLE else crop
            val edge = if (draft != null) dp(22) else 0      // room for the finger around the corners
            val s = shape * seen.w / seen.h
            val w = minOf((r - l - 2 * edge).toFloat(), (b - t - 2 * edge) * s); val h = w / s
            val x = (r - l - w) / 2; val y = (b - t - h) / 2
            place.set(x, y, x + w, y + h)
            // The film is laid out so large that the piece fills its place. What sticks out is covered.
            val wide = w / seen.w; val high = h / seen.h
            val left = (x - seen.l * wide).roundToInt(); val top = (y - seen.t * high).roundToInt()
            surface.measure(MeasureSpec.makeMeasureSpec(wide.roundToInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(high.roundToInt(), MeasureSpec.EXACTLY))
            surface.layout(left, top, left + wide.roundToInt(), top + high.roundToInt())
            systemGestureExclusionRects = if (draft != null) listOf(Rect(0, 0, width, height)) else emptyList()
            invalidate()
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val w = width.toFloat(); val h = height.toFloat()
            fun around(box: RectF, color: Int) {
                paint.style = Paint.Style.FILL; paint.color = color
                canvas.drawRect(0f, 0f, w, box.top, paint); canvas.drawRect(0f, box.bottom, w, h, paint)
                canvas.drawRect(0f, box.top, box.left, box.bottom, paint); canvas.drawRect(box.right, box.top, w, box.bottom, paint)
            }
            if (draft == null && !crop.whole) around(place, if (mode == Mode.Full) BLACK else INK)
            val f = draft ?: return
            val box = RectF(place.left + f.l * place.width(), place.top + f.t * place.height(), place.left + f.r * place.width(), place.top + f.b * place.height())
            around(box, 0xA6000000.toInt())
            paint.style = Paint.Style.STROKE; paint.color = 0x66FFFFFF; paint.strokeWidth = dp
            for (i in 1..2) {
                canvas.drawLine(box.left + box.width() * i / 3, box.top, box.left + box.width() * i / 3, box.bottom, paint)
                canvas.drawLine(box.left, box.top + box.height() * i / 3, box.right, box.top + box.height() * i / 3, paint)
            }
            paint.color = WHITE; paint.strokeWidth = 1.5f * dp; canvas.drawRect(box, paint)
            paint.strokeWidth = 4 * dp; paint.color = ACCENT
            val arm = minOf(22 * dp, box.width() / 3, box.height() / 3)
            for ((cx, dx) in listOf(box.left to arm, box.right to -arm)) for ((cy, dy) in listOf(box.top to arm, box.bottom to -arm)) {
                canvas.drawLine(cx - dx.sign * 2 * dp, cy, cx + dx, cy, paint); canvas.drawLine(cx, cy - dy.sign * 2 * dp, cx, cy + dy, paint)
            }
        }

        @Suppress("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val film = Desk.film ?: return false
            if (draft != null) return pull(e)
            fun time() = (from + (e.x - downX) / width * minOf(4_000_000L, film.micros / 2)).toLong()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; from = -1 }
                MotionEvent.ACTION_MOVE -> {
                    if (from < 0 && abs(e.x - downX) > slop) { from = Desk.at; downX = e.x }
                    if (from >= 0) scrub(time(), false)
                }
                MotionEvent.ACTION_UP -> if (from >= 0) scrub(time(), true) else toggle()
                MotionEvent.ACTION_CANCEL -> if (from >= 0) scrub(time(), true)
            }
            return true
        }

        /** A corner or side pulls that corner or side; inside, the whole frame moves. */
        private fun pull(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val f = draft!!
                    downX = e.x; downY = e.y; held = f
                    fun side(at: Float, low: Float, high: Float): Int {
                        val near = minOf(30 * dp, (high - low) / 3)  // inside; outside the finger may be further away
                        return if (at < low + near && abs(at - low) <= abs(at - high)) -1 else if (at > high - near) 1 else 0
                    }
                    sideX = side(e.x, place.left + f.l * place.width(), place.left + f.r * place.width())
                    sideY = side(e.y, place.top + f.t * place.height(), place.top + f.b * place.height())
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> held?.let {
                    val dx = (e.x - downX) / place.width(); val dy = (e.y - downY) / place.height()
                    draft = if (sideX == 0 && sideY == 0) it.move(dx, dy) else it.pull(sideX, sideY, dx, dy, ratio)
                    frameNote()
                }
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) held = null
            return true
        }
    }
}
