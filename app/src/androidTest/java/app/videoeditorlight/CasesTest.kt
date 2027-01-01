package app.videoeditorlight

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saves every film of tools/cases.py on the phone. What comes out is measured on the computer. */
class CasesTest {
    @Test fun all() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val out = context.getExternalFilesDir(null)!!
        val failed = ArrayList<String>()
        for (line in File("/data/local/tmp/cases.txt").readLines().filter { it.isNotBlank() }) {
            val (name, film, what) = line.split("|")
            try {
                val source = Film(context, Uri.fromFile(File(context.cacheDir, film).also { if (!it.exists()) File("/data/local/tmp/$film").copyTo(it) })).apply { findKeys() }
                val words = what.split(" ")
                val edit = Edit(words[0].split(",").map { p ->
                    val (time, speed) = p.split("@"); val (from, to) = time.split("-")
                    Part(from.toLong(), if (to == "end") source.micros else to.toLong(), speed.toFloat())
                }, "mute" in words, words.firstOrNull { it.startsWith("crop=") }?.substring(5)?.split(",")?.map { it.toFloat() }?.let { (l, t, r, b) -> Frame(l, t, r, b) })
                val file = File(out, "$name.mp4").apply { delete() }
                val began = System.nanoTime()
                var pictures = 0                             // the memory clean-up comes all the time: it once froze the picture
                val made = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE).use { export(source, edit, it.fileDescriptor, { false }, { if (++pictures % 15 == 0) System.gc() }) }
                Log.i("Case", "$name ${if (made.copied) "copied" else "encoded"} ${if (made.silent) "silent" else "sound"} ${(System.nanoTime() - began) / 1_000_000} ms label=${edit.crop == null && source.copies(edit.kept)} rate=${source.rate} shuffled=${source.shuffled} keys=${source.keys.take(4)} first=${source.first} micros=${source.micros}")
            } catch (e: Throwable) { Log.e("Case", "$name failed", e); failed += "$name: $e" }
        }
        assertTrue(failed.toString(), failed.isEmpty())
    }
}
