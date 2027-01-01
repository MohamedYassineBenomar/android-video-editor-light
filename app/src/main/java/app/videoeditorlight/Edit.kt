package app.videoeditorlight

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A stretch of the film, in microseconds of the original. [off] = it is left out. */
data class Part(val from: Long, val to: Long, val speed: Float = 1f, val off: Boolean = false) {
    /** How long it plays in the new film, in microseconds. */
    val length get() = (to - from) / speed.toDouble()
}

/** The piece of the picture that stays: shares of its width and height, seen upright. */
data class Frame(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w get() = r - l
    val h get() = b - t
    val whole get() = w > .995f && h > .995f

    fun move(dx: Float, dy: Float): Frame { val x = dx.coerceIn(-l, 1 - r); val y = dy.coerceIn(-t, 1 - b); return Frame(l + x, t + y, r + x, b + y) }

    /** Pulls the left (-1) or right (1) side by [dx], the top (-1) or bottom (1) by [dy]. [shape], width by height in shares, stays as it is. */
    fun pull(sideX: Int, sideY: Int, dx: Float, dy: Float, shape: Float?): Frame {
        if (shape == null) return Frame(
            if (sideX < 0) (l + dx).coerceIn(0f, r - LEAST) else l, if (sideY < 0) (t + dy).coerceIn(0f, b - LEAST) else t,
            if (sideX > 0) (r + dx).coerceIn(l + LEAST, 1f) else r, if (sideY > 0) (b + dy).coerceIn(t + LEAST, 1f) else b)
        val x = (l + r) / 2; val y = (t + b) / 2
        val byX = w + sideX * dx; val byY = (h + sideY * dy) * shape
        val wish = if (sideY == 0 || sideX != 0 && abs(byX - w) > abs(byY - w)) byX else byY
        val room = min(when (sideX) { -1 -> r; 1 -> 1 - l; else -> 2 * min(x, 1 - x) }, shape * when (sideY) { -1 -> b; 1 -> 1 - t; else -> 2 * min(y, 1 - y) })
        val wide = max(wish, LEAST * max(1f, shape)).coerceAtMost(room); val high = wide / shape
        val left = when (sideX) { -1 -> r - wide; 1 -> l; else -> x - wide / 2 }; val top = when (sideY) { -1 -> b - high; 1 -> t; else -> y - high / 2 }
        return Frame(left, top, left + wide, top + high)
    }

    /** Where this piece lies in the stored picture, which is shown after a clockwise turn of [turned] degrees. */
    fun stored(turned: Int) = when (turned) { 90 -> Frame(t, 1 - r, b, 1 - l); 180 -> Frame(1 - r, 1 - b, 1 - l, 1 - t); 270 -> Frame(1 - b, l, 1 - t, r); else -> this }

    override fun toString() = String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", l, t, r, b)

    companion object {
        const val LEAST = .12f
        val WHOLE = Frame(0f, 0f, 1f, 1f)
        /** The largest of this shape, in the middle. */
        fun of(shape: Float): Frame { val w = min(1f, shape) / 2; val h = min(1f, 1 / shape) / 2; return Frame(.5f - w, .5f - h, .5f + w, .5f + h) }
    }
}

/** What the user made of the film. The parts always cover the whole film, so nothing is ever lost. */
data class Edit(val parts: List<Part>, val mute: Boolean = false, val crop: Frame? = null) {
    constructor(micros: Long) : this(listOf(Part(0, micros)))

    /** What stays. Neighbours with the same speed are one piece. */
    val kept: List<Part> by lazy {
        val out = ArrayList<Part>()
        for (p in parts) if (!p.off && p.to > p.from) {
            val last = out.lastOrNull()
            if (last != null && last.to == p.from && last.speed == p.speed) out[out.size - 1] = last.copy(to = p.to) else out += p
        }
        out
    }
    val length get() = kept.sumOf { it.length }

    /** The part at this moment. The player counts in milliseconds, so a part begins up to one early. */
    fun at(time: Long) = parts.indexOfLast { it.from <= time + 1000 }.coerceAtLeast(0)

    /** Null if there is already a cut there. */
    fun split(time: Long, least: Long): Edit? {
        val i = parts.indexOfFirst { time > it.from && time < it.to }
        if (i < 0 || parts.any { abs(it.from - time) < least || abs(it.to - time) < least }) return null
        val p = parts[i]
        return copy(parts = parts.take(i) + p.copy(to = time) + p.copy(from = time) + parts.drop(i + 1))
    }

    fun change(i: Int, how: (Part) -> Part) = copy(parts = parts.mapIndexed { k, p -> if (k == i) how(p) else p })

    /** Moves the border between part [edge]-1 and part [edge]. */
    fun move(edge: Int, time: Long): Edit {
        val t = time.coerceIn(parts[edge - 1].from, parts[edge].to)
        return copy(parts = parts.mapIndexed { k, p -> when (k) { edge - 1 -> p.copy(to = t); edge -> p.copy(from = t); else -> p } })
    }

    /** Pulling the very start or end inwards leaves out what lies before or after it. */
    fun openStart() = copy(parts = listOf(Part(0, 0, off = true)) + parts)
    fun openEnd() = parts.last().to.let { copy(parts = parts + Part(it, it, off = true)) }
    fun tidy() = copy(parts = parts.filter { it.to > it.from })

    override fun toString() = kept.joinToString(",") { "${it.from}-${it.to}@${it.speed}" } + (if (crop != null) " crop=$crop" else "") + if (mute) " mute" else ""
}

fun times(speed: Float) = (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "×"
fun clock(micros: Long): String { val c = micros / 10_000; return String.format(Locale.ROOT, "%d:%02d.%02d", c / 6000, c / 100 % 60, c % 100) }
