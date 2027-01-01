package app.videoeditorlight

import java.util.Locale
import kotlin.math.abs

/** A stretch of the film, in microseconds of the original. [off] = it is left out. */
data class Part(val from: Long, val to: Long, val speed: Float = 1f, val off: Boolean = false) {
    /** How long it plays in the new film, in microseconds. */
    val length get() = (to - from) / speed.toDouble()
}

/** What the user made of the film. The parts always cover the whole film, so nothing is ever lost. */
data class Edit(val parts: List<Part>, val mute: Boolean = false) {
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

    override fun toString() = kept.joinToString(",") { "${it.from}-${it.to}@${it.speed}" } + if (mute) " mute" else ""
}

fun times(speed: Float) = (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "×"
fun clock(micros: Long): String { val c = micros / 10_000; return String.format(Locale.ROOT, "%d:%02d.%02d", c / 6000, c / 100 % 60, c % 100) }
