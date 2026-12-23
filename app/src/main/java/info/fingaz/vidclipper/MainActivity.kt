package info.fingaz.vidclipper

import android.content.Context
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
import android.widget.SeekBar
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
    private lateinit var zoomSlider: Slider
    private lateinit var timeView: TextView
    private lateinit var fastCheck: CheckBox
    private lateinit var trimButton: Button
    private lateinit var playButton: Button
    private lateinit var progress: ProgressBar
    private lateinit var playbackBar: SeekBar

    private var durationMs = 0
    private var busy = false
    private var pendingOut: File? = null
    private var pendingName: String? = null
    private var zoomAnchorIsStart = true
    private var lastPreviewSeek = 0L

    @Volatile
    private var alive = true

    /** Trim implementation; tests replace this to avoid touching real codecs. */
    internal var trimmer: (Context, Uri, File, Long, Long, String, Boolean) -> Unit =
        { ctx, uri, out, s, e, ext, fast ->
            if (fast) Trimmer.fastCut(ctx, uri, out, s, e, ext) else Trimmer.reencode(ctx, uri, out, s, e, ext)
        }

    private val heartbeat = java.util.concurrent.atomic.AtomicInteger(0)
    private val hb = object : Runnable {
        override fun run() {
            heartbeat.incrementAndGet()
            main.postDelayed(this, 500)
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val playbackPoll = object : Runnable {
        override fun run() {
            playbackBar.progress = player.currentPosition.toInt()
            main.postDelayed(this, 200)
        }
    }

    private val createDoc =
        registerForActivityResult(ActivityResultContracts.CreateDocument("video/*")) { uri ->
            val f = pendingOut
            if (uri != null && f != null) {
                try {
                    contentResolver.openOutputStream(uri)?.use { f.inputStream().copyTo(it) }
                    toast("Saved ${pendingName ?: uri.lastPathSegment}")
                } catch (t: Throwable) {
                    toast("Save failed: ${t.message}")
                }
            }
            pendingOut = null
            pendingName = null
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
        zoomSlider = findViewById(R.id.zoomSlider)
        timeView = findViewById(R.id.time)
        fastCheck = findViewById(R.id.fast)
        trimButton = findViewById(R.id.trim)
        playButton = findViewById(R.id.play)
        progress = findViewById(R.id.progress)
        playbackBar = findViewById(R.id.playbackBar)
        playbackBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) player.seekTo(progress.toLong())
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        findViewById<TextView>(R.id.version).text =
            "VidClipper ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

        player = ExoPlayer.Builder(this).build()
        playerView.player = player
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playButton.setText(if (isPlaying) R.string.pause else R.string.play)
                if (isPlaying) {
                    main.removeCallbacks(stopAtEnd)
                    main.post(stopAtEnd)
                    main.removeCallbacks(playbackPoll)
                    main.post(playbackPoll)
                } else {
                    main.removeCallbacks(playbackPoll)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                log("player error: ${error.errorCodeName} ${error.message}")
                if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED) {
                    player.prepare()
                    return
                }
                toast("Cannot play: ${error.errorCodeName}")
            }
        })

        startSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                zoomAnchorIsStart = true
                val newEnd = Clips.clampStart(value, endSlider.value)
                if (newEnd != endSlider.value) endSlider.value = newEnd
                previewSeek(Clips.sec(value))
            }
            updateTime()
        }
        endSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                zoomAnchorIsStart = false
                val newStart = Clips.clampEnd(value, startSlider.value)
                if (newStart != startSlider.value) startSlider.value = newStart
                previewSeek(Clips.sec(value))
            }
            updateTime()
        }

        zoomSlider.addOnChangeListener { _, _, _ -> applyZoom() }

        val endSeek = object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) { player.seekTo(Clips.sec(slider.value)) }
        }
        startSlider.addOnSliderTouchListener(endSeek)
        endSlider.addOnSliderTouchListener(endSeek)

        findViewById<Button>(R.id.open).setOnClickListener { openDoc.launch(arrayOf("video/*")) }
        playButton.setOnClickListener { togglePlay() }
        trimButton.setOnClickListener { startTrim() }

        val uri = intentUri(intent)
        log("onCreate uri=$uri")
        if (uri == null) {
            fileNameView.text = getString(R.string.no_file)
            trimButton.isEnabled = false
            playButton.isEnabled = false
            playerView.useController = false
            startSlider.isEnabled = false
            endSlider.isEnabled = false
            zoomSlider.isEnabled = false
            playbackBar.isEnabled = false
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

    private fun startMs(): Long = Clips.sec(startSlider.value)
    private fun endMs(): Long = Clips.sec(endSlider.value)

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
                val durSec = Clips.durationSec(dur)
                zoomSlider.value = 0f
                startSlider.isEnabled = true
                endSlider.isEnabled = true
                zoomSlider.isEnabled = true
                playbackBar.isEnabled = true
                playbackBar.max = dur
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
        timeView.text = getString(R.string.range, Clips.fmt(s), Clips.fmt(e), Clips.fmt(e - s))
    }

    /** Throttled preview seek so a fast drag doesn't cancel/restart ExoPlayer seeks. */
    private fun previewSeek(posMs: Long) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPreviewSeek < 60) return
        lastPreviewSeek = now
        player.seekTo(posMs)
    }

    /** Narrows/widens the trim-slider window around the current selection. */
    private fun applyZoom() {
        if (durationMs <= 0) return
        val sMs = startMs()
        val eMs = endMs()
        val center = if (zoomAnchorIsStart) sMs else eMs
        val win = Clips.zoomWindow(durationMs.toLong(), zoomSlider.value.toInt(), center)
        // Never shrink below the current selection so zooming never moves the handles.
        val ws = minOf(win[0], sMs)
        val we = maxOf(win[1], eMs)
        val sSec = ws / 1000f
        val eSec = we / 1000f
        startSlider.valueTo = eSec
        startSlider.valueFrom = sSec
        startSlider.value = sMs / 1000f
        endSlider.valueTo = eSec
        endSlider.valueFrom = sSec
        endSlider.value = eMs / 1000f
        updateTime()
    }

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
        progress.isIndeterminate = false
        progress.max = 100
        progress.progress = 0
        Trimmer.onProgress = { p -> main.post { if (busy) progress.progress = p } }
        val fast = fastCheck.isChecked
        log("trim start=$s end=$e fast=$fast")
        io.execute {
            try {
                doTrim(uri, s, e, fast)
            } catch (t: Throwable) {
                val sw = java.io.StringWriter()
                t.printStackTrace(java.io.PrintWriter(sw))
                log("trim failed: ${t.javaClass.simpleName}: ${t.message}\n$sw")
                val msg = "Trim failed: ${t.javaClass.simpleName}: ${t.message}"
                val trace = sw.toString()
                main.post {
                    toast(msg)
                    showStackDialog("Trim failed", trace)
                    resetUi()
                }
            }
        }
    }

    private fun doTrim(uri: Uri, startMs: Long, endMs: Long, fast: Boolean) {
        val inName = queryName(uri)
        val (base, ext) = Clips.splitName(inName)
        val outExt = Clips.outputExt(ext)

        val outCache = File(cacheDir, "out.$outExt")
        outCache.delete()
        trimmer(this, uri, outCache, startMs * 1000, endMs * 1000, outExt, fast)
        log("doTrim: trimmer done out=${outCache.length()}b scheme=${uri.scheme}")
        main.post { toast("Saving…") }

        when (uri.scheme) {
            "file" -> {
                val dir = File(uri.path ?: error("no path")).parentFile ?: error("no parent dir")
                val n = Clips.nextFreeNumber(base, ext) { File(dir, it).exists() }
                val f = File(dir, Clips.outputName(base, ext, n))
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
                        val n = Clips.nextFreeNumber(base, ext) { it in taken }
                        val name = Clips.outputName(base, ext, n)
                        val outUri = DocumentsContract.createDocument(contentResolver, parent, Clips.mimeOf(ext), name)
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
                pendingName = Clips.outputName(base, ext, 1)
                log("doTrim: launching save picker as $pendingName")
                main.post { createDoc.launch(Clips.outputName(base, ext, 1)) }
            }
        }
    }

    /** Folder document URI for the original's parent, via its document tree. */
    private fun treeParent(uri: Uri): Uri? = try {
        val parent = Clips.parentTreeId(DocumentsContract.getTreeDocumentId(uri))
        if (parent == null) null else DocumentsContract.buildDocumentUriUsingTree(uri, parent)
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

    private fun resetUi() {
        busy = false
        trimButton.isEnabled = true
        progress.visibility = ProgressBar.GONE
        progress.isIndeterminate = true
        progress.progress = 0
        Trimmer.onProgress = null
    }

    /** Dialog showing a stack trace; tapping the message copies it. */
    private fun showStackDialog(title: String, trace: String, onClose: (() -> Unit)? = null) {
        val d = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(trace)
            .setPositiveButton("Close") { _, _ -> onClose?.invoke() }
            .show()
        d.findViewById<TextView>(android.R.id.message)?.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("VidClipper", trace))
            toast("Copied")
        }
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
                    showStackDialog("VidClipper crashed", trace) {
                        if (onMain) Looper.getMainLooper().quit()
                    }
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

    override fun onPause() {
        super.onPause()
        player.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        alive = false
        main.removeCallbacks(hb)
        main.removeCallbacks(stopAtEnd)
        player.release()
    }
}
