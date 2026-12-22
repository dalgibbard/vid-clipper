package info.fingaz.vidclipper

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.google.android.material.slider.Slider
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Minimal video trimmer. Receives a video via ACTION_VIEW / ACTION_SEND from any
 * file manager (or the in-app picker), lets the user pick a range with live
 * preview, and writes the cut back next to the original as <name>_1.<ext>
 * (incrementing on collision).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var player: ExoPlayer
    private lateinit var fileNameView: TextView
    private lateinit var startSlider: Slider
    private lateinit var endSlider: Slider
    private lateinit var timeView: TextView
    private lateinit var fastCheck: CheckBox
    private lateinit var trimButton: Button
    private lateinit var playButton: Button
    private lateinit var progress: ProgressBar

    private var durationMs = 0
    private var busy = false
    private var pendingOut: File? = null

    @Volatile
    private var alive = true

    private val heartbeat = java.util.concurrent.atomic.AtomicInteger(0)
    private val hb = object : Runnable {
        override fun run() {
            heartbeat.incrementAndGet()
            main.postDelayed(this, 500)
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val createDoc =
        registerForActivityResult(ActivityResultContracts.CreateDocument("video/*")) { uri ->
            val f = pendingOut
            if (uri != null && f != null) {
                try {
                    contentResolver.openOutputStream(uri)?.use { f.inputStream().copyTo(it) }
                    toast("Saved ${uri.lastPathSegment}")
                } catch (t: Throwable) {
                    toast("Save failed: ${t.message}")
                }
            }
            pendingOut = null
            resetUi()
        }

    private val openDoc =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) load(uri)
        }

    private val stopAtEnd = object : Runnable {
        override fun run() {
            if (!player.isPlaying) return
            if (player.currentPosition >= endMs()) {
                player.pause()
                player.seekTo(endMs())
            } else {
                main.postDelayed(this, 100)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashTrap()
        installWatchdog()
        setContentView(R.layout.activity_main)
        playerView = findViewById(R.id.video)
        fileNameView = findViewById(R.id.fileName)
        startSlider = findViewById(R.id.startSlider)
        endSlider = findViewById(R.id.endSlider)
        timeView = findViewById(R.id.time)
        fastCheck = findViewById(R.id.fast)
        trimButton = findViewById(R.id.trim)
        playButton = findViewById(R.id.play)
        progress = findViewById(R.id.progress)
        findViewById<TextView>(R.id.version).text =
            "VidClipper ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

        player = ExoPlayer.Builder(this).build()
        playerView.player = player
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playButton.setText(if (isPlaying) R.string.pause else R.string.play)
            }

            override fun onPlayerError(error: PlaybackException) {
                log("player error: ${error.errorCodeName} ${error.message}")
                toast("Cannot play: ${error.errorCodeName}")
            }
        })

        startSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser && value > endSlider.value) endSlider.value = value
            if (fromUser) player.seekTo(sec(value))
            updateTime()
        }
        endSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser && value < startSlider.value) startSlider.value = value
            if (fromUser) player.seekTo(sec(value))
            updateTime()
        }

        findViewById<Button>(R.id.open).setOnClickListener { openDoc.launch(arrayOf("video/*")) }
        playButton.setOnClickListener { togglePlay() }
        trimButton.setOnClickListener { startTrim() }

        val uri = intentUri(intent)
        log("onCreate uri=$uri")
        if (uri == null) {
            fileNameView.text = getString(R.string.no_file)
            trimButton.isEnabled = false
            playButton.isEnabled = false
        } else {
            load(uri)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val uri = intentUri(intent)
        log("onNewIntent uri=$uri")
        if (uri != null) load(uri)
    }

    private fun intentUri(intent: Intent): Uri? = intent.data
        ?: (if (intent.action == Intent.ACTION_SEND)
            androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) else null)

    private fun sec(v: Float): Long = (v * 1000).toLong()

    private fun startMs(): Long = sec(startSlider.value)
    private fun endMs(): Long = sec(endSlider.value)

    private fun load(uri: Uri) {
        log("load $uri")
        io.execute {
            val name = queryName(uri)
            val dur = durationOf(uri)
            log("loaded name=$name dur=$dur")
            main.post {
                durationMs = dur
                fileNameView.text = name
                trimButton.isEnabled = true
                playButton.isEnabled = true
                val durSec = (dur / 1000f).coerceAtLeast(0.5f)
                startSlider.valueTo = durSec
                endSlider.valueTo = durSec
                startSlider.value = 0f
                endSlider.value = durSec
                updateTime()
                player.setMediaItem(MediaItem.fromUri(uri))
                player.prepare()
                player.seekTo(0)
            }
        }
    }

    private fun togglePlay() {
        if (player.isPlaying) {
            player.pause()
            return
        }
        val s = startMs()
        val e = endMs()
        if (player.currentPosition < s || player.currentPosition >= e) player.seekTo(s)
        player.play()
        main.removeCallbacks(stopAtEnd)
        main.post(stopAtEnd)
    }

    private fun queryName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else uri.lastPathSegment ?: "video"
        } ?: (uri.lastPathSegment ?: "video")
    } catch (_: Exception) {
        uri.lastPathSegment ?: "video"
    }

    private fun durationOf(uri: Uri): Int {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(this, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
        } catch (_: Exception) {
            0
        } finally {
            runCatching { r.release() }
        }
    }

    private fun updateTime() {
        val s = startMs()
        val e = endMs()
        timeView.text = getString(R.string.range, fmt(s), fmt(e), fmt(e - s))
    }

    private fun fmt(ms: Long): String =
        String.format(Locale.US, "%d:%06.3f", ms / 1000, (ms % 1000) / 1000.0)

    private fun startTrim() {
        val uri = player.currentMediaItem?.localConfiguration?.uri ?: return
        if (busy || durationMs == 0) return
        val s = startMs()
        val e = endMs()
        if (e - s < 100) {
            toast("Pick a longer range")
            return
        }
        busy = true
        trimButton.isEnabled = false
        progress.visibility = ProgressBar.VISIBLE
        val fast = fastCheck.isChecked
        log("trim start=$s end=$e fast=$fast")
        io.execute {
            try {
                doTrim(uri, s, e, fast)
            } catch (t: Throwable) {
                log("trim failed: ${t.message}")
                main.post {
                    toast("Trim failed: ${t.message}")
                    resetUi()
                }
            }
        }
    }

    private fun doTrim(uri: Uri, startMs: Long, endMs: Long, fast: Boolean) {
        val inName = queryName(uri)
        val ext = inName.substringAfterLast('.', "").lowercase()
        val base = inName.substringBeforeLast('.', inName)
        val outExt = ext.ifEmpty { "mp4" }

        val outCache = File(cacheDir, "out.$outExt")
        if (fast) {
            Trimmer.fastCut(this, uri, outCache, startMs * 1000, endMs * 1000, outExt)
        } else {
            Trimmer.reencode(this, uri, outCache, startMs * 1000, endMs * 1000, outExt)
        }

        when (uri.scheme) {
            "file" -> {
                val dir = File(uri.path ?: error("no path")).parentFile ?: error("no parent dir")
                var n = 1
                lateinit var f: File
                do {
                    f = File(dir, "${base}_$n.$outExt")
                    n++
                } while (f.exists())
                outCache.copyTo(f, overwrite = true)
                log("saved ${f.name}")
                main.post {
                    toast("Saved ${f.name}")
                    resetUi()
                }
            }
            else -> {
                // Try to write next to the original; fall back to the system
                // save picker when the URI grant is read-only.
                val parent = treeParent(uri) ?: mediaParent(uri)
                if (parent != null) {
                    try {
                        val taken = childNames(parent)
                        var n = 1
                        lateinit var name: String
                        do {
                            name = "${base}_$n.$outExt"
                            n++
                        } while (name in taken)
                        val outUri = DocumentsContract.createDocument(contentResolver, parent, mimeOf(ext), name)
                        if (outUri != null) {
                            contentResolver.openOutputStream(outUri)?.use { outCache.inputStream().copyTo(it) }
                                ?: error("cannot write $outUri")
                            log("saved $name")
                            main.post {
                                toast("Saved $name")
                                resetUi()
                            }
                            return
                        }
                    } catch (t: Throwable) {
                        log("direct save failed: ${t.message}")
                    }
                }
                pendingOut = outCache
                main.post { createDoc.launch("${base}_1.$outExt") }
            }
        }
    }

    /** Folder document URI for the original's parent, via its document tree. */
    private fun treeParent(uri: Uri): Uri? = try {
        val tree = DocumentsContract.getTreeDocumentId(uri)
        val parent = tree.substringBeforeLast('/', "")
        if (parent.isEmpty()) null else DocumentsContract.buildDocumentUriUsingTree(uri, parent)
    } catch (_: Exception) {
        null
    }

    /** Folder document URI for MediaStore URIs (content://media/...). */
    private fun mediaParent(uri: Uri): Uri? {
        val auth = uri.authority ?: return null
        if (!auth.contains("providers.media")) return null
        return try {
            contentResolver.query(uri, arrayOf("parent"), null, null, null)?.use {
                if (it.moveToFirst()) {
                    val p = it.getString(0)
                    if (p != null) DocumentsContract.buildDocumentUri("com.android.providers.media.documents", p) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun childNames(parent: Uri): Set<String> = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            parent, DocumentsContract.getDocumentId(parent)
        )
        contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            val set = HashSet<String>()
            while (it.moveToNext()) it.getString(0)?.let { n -> set.add(n) }
            set
        } ?: emptySet()
    } catch (_: Exception) {
        emptySet()
    }

    private fun mimeOf(ext: String): String = when (ext) {
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "3gp" -> "video/3gpp"
        "m4v" -> "video/x-m4v"
        else -> "video/mp4"
    }

    private fun resetUi() {
        busy = false
        trimButton.isEnabled = true
        progress.visibility = ProgressBar.GONE
    }

    private fun toast(msg: String) {
        main.post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
    }

    private fun log(msg: String) {
        android.util.Log.i("VidClipper", msg)
        runCatching { File(filesDir, "vidclipper.log").appendText("${System.currentTimeMillis()} $msg\n") }
    }

    /** Samples the main thread; dumps its stack to logcat/log if the UI freezes. */
    private fun installWatchdog() {
        val mainThread = Looper.getMainLooper().thread
        main.post(hb)
        Thread {
            var last = -1
            var stuck = 0
            while (alive) {
                Thread.sleep(1000)
                val cur = heartbeat.get()
                if (cur == last) stuck++ else { stuck = 0; last = cur }
                if (stuck >= 3) {
                    val stack = mainThread.stackTrace.joinToString("\n")
                    log("MAIN STUCK:\n$stack")
                    stuck = 0
                }
            }
        }.apply { isDaemon = true; name = "watchdog" }.start()
    }

    /**
     * Shows uncaught exceptions in a dialog (and saves them) so they can be
     * reported. On the main thread the handler keeps a nested looper alive so
     * the dialog stays interactive; nothing blocks waiting on it.
     */
    private fun installCrashTrap() {
        val mainThread = Looper.getMainLooper().thread
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val sw = StringWriter()
            e.printStackTrace(PrintWriter(sw))
            val trace = sw.toString()
            runCatching { File(filesDir, "last-crash.txt").writeText(trace) }
            android.util.Log.e("VidClipper", "CRASH on ${t.name}", e)
            val onMain = t === mainThread
            val show = Runnable {
                runCatching {
                    AlertDialog.Builder(this)
                        .setTitle("VidClipper crashed")
                        .setMessage(trace)
                        .setPositiveButton("Close") { _, _ ->
                            if (onMain) Looper.getMainLooper().quit()
                        }
                        .setCancelable(false)
                        .show()
                }
            }
            if (onMain) {
                show.run()
                Looper.loop()
            } else {
                main.post(show)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        alive = false
        main.removeCallbacks(hb)
        main.removeCallbacks(stopAtEnd)
        player.release()
    }
}
