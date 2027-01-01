package app.videoeditorlight

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The whole film as one strip. Left out parts are dark. Slide on the strip to look around, pull a grip below it to move a border. */
class Timeline(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val side = 18 * dp
    private val top = 8 * dp
    private val tall = 54 * dp
    private val bottom get() = top + tall
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE; textSize = 12 * dp; textAlign = Paint.Align.CENTER; typeface = BOLD }
    private val box = RectF()
    private val rounded = Path()

    var film: Film? = null; set(value) { field = value; invalidate() }
    var edit: Edit? = null; set(value) { field = value; invalidate() }
    var thumbs: Array<Bitmap?> = emptyArray(); set(value) { field = value; invalidate() }
    var at = 0L; set(value) { if (field != value) { field = value; invalidate() } }
    var selected = 0; set(value) { if (field != value) { field = value; invalidate() } }

    /** The user slides to a moment; [done] once the finger is lifted. */
    var onScrub: (time: Long, done: Boolean) -> Unit = { _, _ -> }
    /** The user pulls a border: the film as it would become, and the moment of the border. */
    var onPull: (edit: Edit, time: Long, done: Boolean) -> Unit = { _, _, _ -> }

    private val micros get() = film?.micros ?: 1
    private fun x(time: Long) = side + (width - 2 * side) * time / micros
    private fun time(x: Float) = ((x - side) / (width - 2 * side) * micros).toLong().coerceIn(0, micros)

    /** How many pictures fill the strip. */
    fun slots(shape: Float) = ceil((width - 2 * side) / (tall * shape.coerceIn(.5f, 2f))).toInt().coerceIn(1, 24)
    val thumbHeight get() = tall.roundToInt()

    init { contentDescription = "Timeline" }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (bottom + 34 * dp).roundToInt())
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { systemGestureExclusionRects = listOf(Rect(0, 0, width, height)) }

    override fun onDraw(canvas: Canvas) {
        val edit = edit ?: return
        val end = width - side
        canvas.save()
        rounded.rewind(); rounded.addRoundRect(side, top, end, bottom, 8 * dp, 8 * dp, Path.Direction.CW)
        canvas.clipPath(rounded)
        paint.color = PANEL; canvas.drawRect(side, top, end, bottom, paint)
        val wide = (end - side) / thumbs.size.coerceAtLeast(1)
        thumbs.forEachIndexed { i, b ->
            if (b == null) return@forEachIndexed
            canvas.save(); canvas.clipRect(side + i * wide, top, side + (i + 1) * wide, bottom)
            val scale = maxOf(wide / b.width, tall / b.height)
            box.set(0f, 0f, b.width * scale, b.height * scale); box.offset(side + i * wide + (wide - box.width()) / 2, top + (tall - box.height()) / 2)
            canvas.drawBitmap(b, null, box, paint); canvas.restore()
        }
        for (p in edit.parts) {
            val a = x(p.from); val b = x(p.to)
            if (p.off) {
                paint.color = 0xD90F1316.toInt(); canvas.drawRect(a, top, b, bottom, paint)
                paint.color = 0x55FF6B6B; paint.strokeWidth = 1.5f * dp
                canvas.save(); canvas.clipRect(a, top, b, bottom)
                var s = a - tall; while (s < b) { canvas.drawLine(s, bottom, s + tall, top, paint); s += 9 * dp }
                canvas.restore()
            } else if (p.speed != 1f) {
                paint.color = if (p.speed > 1) 0x66FF9F43 else 0x664A90E2; canvas.drawRect(a, top, b, bottom, paint)
                val text = times(p.speed); val w = words.measureText(text) + 10 * dp
                if (b - a > w) {
                    paint.color = 0xCC0F1316.toInt(); box.set((a + b - w) / 2, top + tall / 2 - 10 * dp, (a + b + w) / 2, top + tall / 2 + 10 * dp); canvas.drawRoundRect(box, 10 * dp, 10 * dp, paint)
                    canvas.drawText(text, (a + b) / 2, top + tall / 2 + 4.3f * dp, words)
                }
            }
        }
        canvas.restore()

        edit.parts.getOrNull(selected)?.takeIf { edit.parts.size > 1 }?.let {   // the part the buttons work on
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 2.5f * dp; paint.color = if (it.off) RED else ACCENT
            canvas.drawRoundRect(x(it.from), top, x(it.to), bottom, 6 * dp, 6 * dp, paint); paint.style = Paint.Style.FILL
        }
        for (e in 0..edit.parts.size) {                      // the grips
            val a = x(if (e == 0) 0 else edit.parts[e - 1].to)
            paint.color = if (pulled == e) ACCENT else WHITE
            canvas.drawRect(a - 1.25f * dp, top, a + 1.25f * dp, bottom + 10 * dp, paint)
            box.set(a - 7 * dp, bottom + 8 * dp, a + 7 * dp, bottom + 26 * dp); canvas.drawRoundRect(box, 5 * dp, 5 * dp, paint)
            paint.color = INK; canvas.drawRect(a - 2.5f * dp, bottom + 13 * dp, a - 1.25f * dp, bottom + 21 * dp, paint); canvas.drawRect(a + 1.25f * dp, bottom + 13 * dp, a + 2.5f * dp, bottom + 21 * dp, paint)
        }
        val now = x(at)
        paint.color = 0xAA000000.toInt(); canvas.drawRect(now - 2.5f * dp, top - 4 * dp, now + 2.5f * dp, bottom + 4 * dp, paint)
        paint.color = YELLOW; canvas.drawRect(now - 1.5f * dp, top - 4 * dp, now + 1.5f * dp, bottom + 4 * dp, paint)
        canvas.drawCircle(now, top - 2 * dp, 5 * dp, paint)
    }

    // ---------------------------------------------------------------- the finger

    private var pulled = -1
    private var line = 0L                                    // where the line was before the border took it along
    val pulling get() = pulled >= 0
    private var snapped = -1L

    /** A finger is not exact. Close to a complete picture (where saving takes no time), or to the line, it lands on it. */
    private fun magnet(time: Long, border: Boolean): Long {
        val near = (6 * dp / (width - 2 * side) * micros).toLong()
        val hit = (if (border && abs(line - time) < near) line else film?.nearestKey(time)?.takeIf { abs(it - time) < near }) ?: -1L
        if (hit != snapped) { snapped = hit; if (hit >= 0 && border) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        return if (hit >= 0) hit else time
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val edit = edit ?: return false
        if (!isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                pulled = -1; line = at
                if (e.y > bottom + 2 * dp) {
                    val edge = (0..edit.parts.size).minBy { abs(x(if (it == 0) 0 else edit.parts[it - 1].to) - e.x) }
                    if (abs(x(if (edge == 0) 0 else edit.parts[edge - 1].to) - e.x) > 28 * dp) return false
                    when (edge) {                            // the very start and end leave something out when pulled inwards
                        0 -> { this.edit = edit.openStart(); pulled = 1 }
                        edit.parts.size -> { this.edit = edit.openEnd(); pulled = edge }
                        else -> pulled = edge
                    }
                    invalidate()
                } else onScrub(magnet(time(e.x), false), false)
            }
            MotionEvent.ACTION_MOVE -> if (pulled >= 0) pull(e.x, false) else onScrub(magnet(time(e.x), false), false)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pulled >= 0) pull(e.x, true) else onScrub(magnet(time(e.x), false), true)
                snapped = -1
            }
        }
        return true
    }

    private fun pull(x: Float, done: Boolean) {
        val moved = edit!!.move(pulled, magnet(time(x), true))
        edit = moved
        val border = moved.parts[pulled].from
        if (done) { pulled = -1; invalidate() }
        onPull(if (done) moved.tidy() else moved, border, done)
    }
}
