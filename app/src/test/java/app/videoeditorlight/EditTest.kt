package app.videoeditorlight

import org.junit.Assert.*
import org.junit.Test

class EditTest {
    private val whole = Edit(10_000_000)

    @Test fun cutAndRemove() {
        val cut = whole.split(3_000_000, 30_000)!!.split(5_000_000, 30_000)!!
        assertEquals(3, cut.parts.size)
        assertEquals("a cut alone changes nothing", listOf(Part(0, 10_000_000)), cut.kept)
        val less = cut.change(1) { it.copy(off = true) }
        assertEquals(listOf(Part(0, 3_000_000), Part(5_000_000, 10_000_000)), less.kept)
        assertEquals(8e6, less.length, 1.0)
        assertEquals("put back", whole.kept, less.change(1) { it.copy(off = false) }.kept)
    }

    @Test fun speeds() {
        val e = whole.split(3_000_000, 30_000)!!.change(0) { it.copy(speed = 3f) }.change(1) { it.copy(speed = .1f) }
        assertEquals(1e6 + 70e6, e.length, 10.0)
        assertEquals("0-3000000@3.0,3000000-10000000@0.1", e.toString())
    }

    @Test fun noCutOnACut() {
        val cut = whole.split(3_000_000, 30_000)!!
        for (t in listOf(0L, 10_000L, 2_990_000, 3_000_000, 3_020_000, 9_990_000, 10_000_000, 11_000_000)) assertNull("$t", cut.split(t, 30_000))
    }

    @Test fun borders() {
        val cut = whole.split(3_000_000, 30_000)!!
        assertEquals(4_000_000, cut.move(1, 4_000_000).parts[0].to)
        assertEquals("not past the end", 1, cut.move(1, 99_000_000).tidy().parts.size)
        assertEquals("start", listOf(Part(2_000_000, 10_000_000)), whole.openStart().move(1, 2_000_000).tidy().kept)
        assertEquals("end", listOf(Part(0, 7_000_000)), whole.openEnd().move(1, 7_000_000).tidy().kept)
        assertEquals("pulled and let go at once", whole, whole.openStart().move(1, 0).tidy())
    }

    @Test fun partUnderTheLine() {
        val cut = whole.split(3_000_400, 30_000)!!
        assertEquals(0, cut.at(2_900_000)); assertEquals("the player says 3.000 s", 1, cut.at(3_000_000)); assertEquals(1, cut.at(10_000_000))
    }

    private fun same(a: Frame, b: Frame) { for ((x, y) in listOf(a.l to b.l, a.t to b.t, a.r to b.r, a.b to b.b)) assertEquals("$a is not $b", x, y, 1e-4f) }

    @Test fun frames() {
        val f = Frame(.2f, .3f, .6f, .8f)
        same(Frame(.6f, .5f, 1f, 1f), f.move(9f, 9f)); same(Frame(0f, .2f, .4f, .7f), f.move(-9f, -.1f))
        same(Frame(.1f, .3f, .6f, .8f), f.pull(-1, 0, -.1f, .5f, null)); same(Frame(.2f, .3f, 1f, .42f), f.pull(1, 1, 9f, -9f, null))
        for (shape in listOf(.3f, 1f, 3.16f)) {
            val g = Frame.of(shape); assertTrue(g.w > .999f || g.h > .999f); assertEquals(shape, g.w / g.h, 1e-3f)
            for (x in -1..1) for (y in -1..1) if (x != 0 || y != 0) for (d in listOf(-2f, -.1f, .05f, .3f, 2f)) {
                val p = g.pull(x, y, d, d / 2, shape)
                assertTrue("$g $x $y $d -> $p", p.l > -1e-4 && p.t > -1e-4 && p.r < 1.0001 && p.b < 1.0001 && p.w > .1 && p.h > .1); assertEquals(shape, p.w / p.h, 1e-2f)
                if (x < 0) assertEquals(g.r, p.r, 1e-4f); if (y > 0) assertEquals(g.t, p.t, 1e-4f)
            }
        }
    }

    @Test fun turnedFrames() {
        val f = Frame(.1f, .2f, .5f, .9f)
        same(Frame(.2f, .5f, .9f, .9f), f.stored(90)); same(Frame(.5f, .1f, .9f, .8f), f.stored(180)); same(Frame(.1f, .1f, .8f, .5f), f.stored(270)); same(f, f.stored(0))
        assertEquals("0-10000000@1.0 crop=0.1000,0.2000,0.5000,0.9000 mute", whole.copy(crop = f, mute = true).toString())
    }

    @Test fun texts() {
        assertEquals("1:05.25", clock(65_250_000)); assertEquals("0.1×", times(.1f)); assertEquals("3×", times(3f)); assertEquals("1.5×", times(1.5f))
    }
}
