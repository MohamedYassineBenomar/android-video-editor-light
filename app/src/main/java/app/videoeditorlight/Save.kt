package app.videoeditorlight

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import kotlin.concurrent.thread

/** What happens once the film is saved. */
enum class Then { Nothing, Story, Share }

sealed interface State {
    data object Idle : State
    class Working(val share: Float) : State
    class Done(val uri: Uri, val millis: Long, val silent: Boolean, var then: Then) : State
    class Failed(val reason: String) : State
}

/** The one film that is being saved, and what the screen shows of it. */
object Work {
    private class Job(val film: Film, val edit: Edit, val then: Then)
    private val main = Handler(Looper.getMainLooper())
    @Volatile var state: State = State.Idle; private set
    var changed: (() -> Unit)? = null
    @Volatile var stop = false
    private var job: Job? = null
    private var made: Triple<Uri, String, State.Done>? = null  // the last film, as long as nothing was changed since

    val busy get() = state is State.Working

    private fun tell(new: State) { state = new; main.post { changed?.invoke() } }
    fun forget() { if (!busy) tell(State.Idle) }

    fun start(context: Context, film: Film, edit: Edit, then: Then) {
        if (busy) return
        made?.let { (uri, what, done) ->
            if (uri == film.uri && what == edit.toString() && then != Then.Nothing && there(context, done.uri)) return tell(State.Done(done.uri, done.millis, done.silent, then))
        }
        stop = false
        job = Job(film, edit, then)
        state = State.Working(0f); changed?.invoke()
        val intent = Intent(context, SaveService::class.java)
        // The service keeps the right to read the film, also when the screen is closed.
        val shared = Intent(intent).apply { clipData = ClipData.newRawUri("", film.uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        try { context.startForegroundService(shared) } catch (e: SecurityException) { context.startForegroundService(intent) }
    }

    private fun there(context: Context, uri: Uri) = runCatching { context.contentResolver.openFileDescriptor(uri, "r")!!.close() }.isSuccess

    /** Runs on the service's thread. */
    fun run(context: Context, progress: (Float) -> Unit) {
        val job = job ?: return
        val film = job.film
        val files = context.contentResolver
        val began = SystemClock.elapsedRealtime()
        var target: Uri? = null
        try {
            val needed = maxOf(film.bitrate, 4_000_000) / 8.0 * (job.edit.length / 1e6) * 1.6 + 30e6
            if (StatFs(Environment.getExternalStorageDirectory().path).availableBytes < needed) throw Trouble("Your phone needs about ${(needed / 1e6).toInt()} MB of free space for this video.")
            target = files.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "${film.name}-edit.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Video Editor Light")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }) ?: throw Trouble("The gallery did not accept a new video.")
            var told = 0L
            val made = files.openFileDescriptor(target, "rw")!!.use { file ->
                export(film, job.edit, file.fileDescriptor, { stop }) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - told > 150) { told = now; tell(State.Working(it)); progress(it) }
                }
            }
            files.update(target, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            val millis = SystemClock.elapsedRealtime() - began
            Log.i(TAG, "done in $millis ms, ${if (made.copied) "copied" else "encoded"}${if (made.silent) ", silent" else ""}: ${job.edit}")
            val done = State.Done(target, millis, made.silent, job.then)
            this.made = Triple(film.uri, job.edit.toString(), done)
            tell(done)
        } catch (e: Throwable) {
            target?.let { runCatching { files.delete(it, null, null) } }
            if (e is Stopped) return tell(State.Idle)
            Log.e(TAG, "failed", e)
            tell(State.Failed(when (e) {
                is Trouble -> e.message!!
                is SecurityException, is java.io.FileNotFoundException -> "The app may no longer open this video. Choose it again."
                is OutOfMemoryError -> "This video is too large for the memory of this phone."
                else -> "This video could not be saved (${e.javaClass.simpleName}: ${e.message})."
            }))
        }
    }
}

/** Keeps the saving going when the user leaves the app or the screen goes dark. */
class SaveService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val notes = getSystemService(NotificationManager::class.java)
        notes.createNotificationChannel(NotificationChannel("save", "Saving", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, note(0), if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (!Work.busy) { stopSelf(id); return START_NOT_STICKY }
        thread(name = "save") {
            val awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "light:save").apply { acquire(3 * 3600_000L) }
            try {
                var told = 0
                Work.run(this) { val percent = (it * 100).toInt(); if (percent >= told + 5) { told = percent; notes.notify(1, note(percent)) } }
            } finally { awake.release() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(id)
        }
        return START_NOT_STICKY
    }

    /** Android 15 and newer allow six hours a day of this kind of work. */
    override fun onTimeout(startId: Int, type: Int) { Work.stop = true; stopSelf() }

    private fun note(percent: Int): Notification = Notification.Builder(this, "save")
        .setSmallIcon(R.drawable.ic_cut).setContentTitle("Saving your video").setOngoing(true).setOnlyAlertOnce(true).setProgress(100, percent, percent == 0)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()
}

// ---------------------------------------------------------------- to other apps

private const val INSTAGRAM = "com.instagram.android"

private fun sending(uri: Uri) = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("", uri) }

fun Activity.share(uri: Uri) = startActivity(Intent.createChooser(sending(uri), null))

/** Opens the film in Instagram's story editor: the same door as "Stories" in Android's own share menu. Null if all went well. */
fun Activity.story(uri: Uri): String? {
    @Suppress("DEPRECATION") val doors = packageManager.queryIntentActivities(sending(uri).setPackage(INSTAGRAM), 0).map { it.activityInfo }.filter { it.exported }
    if (doors.isEmpty()) { share(uri); return "Instagram is not on this phone. The video is saved." }
    val story = doors.firstOrNull { it.name.endsWith(".StoryShareHandlerActivity") } ?: doors.firstOrNull { it.name.contains("story", true) }
    val intent = sending(uri).apply { if (story != null) component = ComponentName(INSTAGRAM, story.name) else setPackage(INSTAGRAM) }
    return try { startActivity(intent); null } catch (e: Exception) { Log.w(TAG, "story", e); share(uri); "Instagram did not open its story. Choose it from the list." }
}
