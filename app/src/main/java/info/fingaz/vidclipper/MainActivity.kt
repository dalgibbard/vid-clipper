package info.fingaz.vidclipper

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.Executors

/**
 * Minimal video trimmer. Receives a video via ACTION_VIEW / ACTION_SEND from any
 * file manager (or the in-app picker), lets the user pick a range on a filmstrip
 * timeline with live looping preview, and writes the cut back next to the
 * original as <name>_1.<ext> (incrementing on collision). Keeps no data between
 * sessions: session logs, crash notes and temp clips are purged on start/exit.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var player: ExoPlayer
    private lateinit var timeline: TimelineView
    private lateinit var fileNameView: TextView
    private lateinit var timeView: TextView
    private lateinit var controls: View
    private lateinit var emptyState: View
    private lateinit var trimButton: Button
    private lateinit var playButton: Button
    private lateinit var progress: ProgressBar
    private lateinit var playbackBar: SeekBar
    private lateinit var modeToggle: MaterialButtonToggleGroup
    private lateinit var modeHint: TextView
    private lateinit var adjustButton: MaterialButton
    private lateinit var adjustSummary: TextView
    private var sheetPlayer: ExoPlayer? = null
    private var sheetPlayerView: PlayerView? = null

    private var durationMs = 0
    private var videoW = 0
    private var videoH = 0
    private var busy = false
    private var pendingOut: File? = null
    private var pendingName: String? = null
    private var lastSavedUri: Uri? = null
    private var lastSavedName: String? = null
    private var currentUri: Uri? = null
    private var lastPreviewSeek = 0L
    private var thumbRun: Runnable? = null
    private var recoveryAttempts = 0

    /** Current audio/video adjustments (never persisted between sessions). */
    internal var edits = Edits()
    private var draft = Edits()

    @Volatile
    private var alive = true

    /** Trim implementation; tests replace this to avoid touching real codecs. */
    internal var trimmer: (Context, Uri, File, Long, Long, String, Boolean, Edits) -> Unit =
        { ctx, uri, out, s, e, ext, fast, edits ->
            if (fast) Trimmer.fastCut(ctx, uri, out, s, e, ext, edits)
            else Trimmer.reencode(ctx, uri, out, s, e, ext, edits)
        }

    private val heartbeat = java.util.concurrent.atomic.AtomicInteger(0)
    private val hb = object : Runnable {
        override fun run() {
            heartbeat.incrementAndGet()
            main.postDelayed(this, 500)
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private val thumbIo = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val playbackPoll = object : Runnable {
        override fun run() {
            val pos = player.currentPosition
            playbackBar.progress = pos.toInt()
            timeline.setPlayhead(pos * 1000L)
            main.postDelayed(this, 200)
        }
    }

    private val createDoc =
        registerForActivityResult(ActivityResultContracts.CreateDocument("video/*")) { uri ->
            val f = pendingOut
            val name = pendingName
            pendingOut = null
            pendingName = null
            if (uri != null && f != null) {
                val expected = name ?: uri.lastPathSegment ?: "clip"
                val actual = queryName(uri)
                // A provider that refuses to overwrite silently appends " (n)"
                // to the name (after the extension); treat that as a collision.
                val renamed = actual.isNotEmpty() && actual != expected
                val existing = renamed || uriSize(uri) > 0
                if (existing) {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.overwrite_title)
                        .setMessage(getString(R.string.overwrite_message, expected))
                        .setPositiveButton(R.string.overwrite) { _, _ ->
                            if (renamed) overwritePicked(uri, f, expected) else saveToPicked(uri, f, expected)
                        }
                        .setNegativeButton(R.string.cancel) { _, _ ->
                            if (renamed) runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
                            runCatching { f.delete() }
                            resetUi()
                        }
                        .setOnCancelListener {
                            if (renamed) runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
                            runCatching { f.delete() }
                            resetUi()
                        }
                        .show()
                } else {
                    saveToPicked(uri, f, expected)
                }
            } else {
                f?.delete()
                resetUi()
            }
        }

    /** Writes a trimmed temp file into the document the system picker returned. */
    private fun saveToPicked(uri: Uri, f: File, name: String) {
        io.execute {
            try {
                writeToUri(uri, f)
                log("saved via picker: $name (${f.length()}b)")
                onSaved(name, uri, f)
            } catch (t: Throwable) {
                log("picker save failed: ${t.javaClass.simpleName}: ${t.message}")
                runCatching { f.delete() }
                toast("Save failed: ${t.message}")
                main.post { resetUi() }
            }
        }
    }

    /**
     * The picker's provider created a fresh doc under an auto-renamed name
     * because the requested one existed. Write the export, remove the old
     * document (when its URI can be derived) and rename the new one to the
     * clean requested name (or the next free `_n` name).
     */
    private fun overwritePicked(newUri: Uri, f: File, requested: String) {
        io.execute {
            try {
                writeToUri(newUri, f)
                siblingUri(newUri, requested)?.let { old ->
                    runCatching { DocumentsContract.deleteDocument(contentResolver, old) }
                        .onFailure { log("delete existing failed: ${it.message}") }
                }
                val (base, ext) = Clips.splitName(requested)
                var finalUri = newUri
                var finalName = queryName(newUri)
                for (n in 1..50) {
                    val candidate = if (n == 1) requested else Clips.outputName(base, ext, n)
                    val r = runCatching { DocumentsContract.renameDocument(contentResolver, newUri, candidate) }.getOrNull()
                    if (r != null && queryName(r) == candidate) {
                        finalUri = r
                        finalName = candidate
                        break
                    }
                }
                log("overwrite picked: requested=$requested final=$finalName")
                onSaved(finalName, finalUri, f)
            } catch (t: Throwable) {
                log("picker overwrite failed: ${t.javaClass.simpleName}: ${t.message}")
                runCatching { f.delete() }
                toast("Save failed: ${t.message}")
                main.post { resetUi() }
            }
        }
    }

    /** Existing sibling document URI for a path-style document id, if derivable. */
    private fun siblingUri(uri: Uri, name: String): Uri? {
        val auth = uri.authority ?: return null
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        if (!id.contains(':') || !id.contains('/')) return null
        val parent = id.substringBeforeLast('/')
        return runCatching { DocumentsContract.buildDocumentUri(auth, "$parent/$name") }.getOrNull()
    }

    /** Truncating write: "wt" so an existing document is replaced, not patched. */
    private fun writeToUri(uri: Uri, src: File) {
        val os = try {
            contentResolver.openOutputStream(uri, "wt")
        } catch (_: IllegalArgumentException) {
            contentResolver.openOutputStream(uri, "w")
        } ?: error("cannot write $uri")
        os.use { out -> src.inputStream().use { it.copyTo(out) } }
    }

    private fun uriSize(uri: Uri): Long = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
        } ?: 0L
    } catch (_: Exception) {
        0L
    }

    private val openDoc =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) load(uri)
        }

    /** Loops the selected range while playing. */
    private val stopAtEnd = object : Runnable {
        override fun run() {
            if (!player.isPlaying) return
            val s = startMs()
            val e = endMs()
            if (e > s && player.currentPosition >= e) {
                player.seekTo(s)
            }
            main.postDelayed(this, 100)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        purgeSessionData()
        installCrashTrap()
        installWatchdog()
        setContentView(R.layout.activity_main)
        playerView = findViewById(R.id.video)
        timeline = findViewById(R.id.timeline)
        fileNameView = findViewById(R.id.fileName)
        timeView = findViewById(R.id.time)
        controls = findViewById(R.id.controls)
        emptyState = findViewById(R.id.emptyState)
        trimButton = findViewById(R.id.trim)
        playButton = findViewById(R.id.play)
        progress = findViewById(R.id.progress)
        playbackBar = findViewById(R.id.playbackBar)
        modeToggle = findViewById(R.id.modeToggle)
        modeHint = findViewById(R.id.modeHint)
        adjustButton = findViewById(R.id.adjust)
        adjustSummary = findViewById(R.id.adjustSummary)

        playbackBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    player.seekTo(progress.toLong())
                    timeline.setPlayhead(progress * 1000L)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        timeline.onRangeChanged = { s, e, draggingStart ->
            updateChip()
            previewSeek((if (draggingStart) s else e) / 1000)
        }
        timeline.onScrub = { us -> previewSeek(us / 1000) }
        timeline.onWindowChanged = { ws, we -> requestThumbs(ws, we) }

        player = buildPlayer()
        playerView.player = player

        modeToggle.addOnButtonCheckedListener { _, _, checked ->
            if (checked) updateModeHint()
        }
        updateModeHint()

        findViewById<Button>(R.id.open).setOnClickListener { openDoc.launch(arrayOf("video/*")) }
        findViewById<Button>(R.id.openBig).setOnClickListener { openDoc.launch(arrayOf("video/*")) }
        playButton.setOnClickListener { togglePlay() }
        trimButton.setOnClickListener { startTrim() }
        findViewById<Button>(R.id.about).setOnClickListener { showAbout() }
        adjustButton.setOnClickListener { showAdjustSheet() }
        findViewById<Button>(R.id.btnStartMinus).setOnClickListener { nudge(start = true, deltaUs = -NUDGE_US) }
        findViewById<Button>(R.id.btnStartPlus).setOnClickListener { nudge(start = true, deltaUs = NUDGE_US) }
        findViewById<Button>(R.id.btnEndMinus).setOnClickListener { nudge(start = false, deltaUs = -NUDGE_US) }
        findViewById<Button>(R.id.btnEndPlus).setOnClickListener { nudge(start = false, deltaUs = NUDGE_US) }

        val uri = intentUri(intent)
        log("onCreate uri=$uri")
        if (uri == null) {
            showEmptyState()
        } else {
            load(uri)
        }
    }

    /** Creates the preview player with its listener (also used to rebuild it after an export). */
    private fun buildPlayer(): ExoPlayer {
        val p = ExoPlayer.Builder(this).build()
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playButton.setText(if (isPlaying) R.string.pause else R.string.play)
                if (isPlaying) {
                    main.removeCallbacks(stopAtEnd)
                    main.post(stopAtEnd)
                    main.removeCallbacks(playbackPoll)
                    main.post(playbackPoll)
                } else {
                    main.removeCallbacks(playbackPoll)
                    main.removeCallbacks(stopAtEnd)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                log("player error: ${error.errorCodeName} ${error.message}")
                if (error.errorCodeName in RECOVERABLE_ERRORS && recoveryAttempts < 2) {
                    recoveryAttempts++
                    val uri = currentUri
                    val pos = player.currentPosition
                    log("recovering from ${error.errorCodeName} (attempt $recoveryAttempts)")
                    main.post {
                        // Drop the GL effect chain, reload, then re-apply it: a
                        // renderer error otherwise leaves the player dead.
                        runCatching { player.setVideoEffects(emptyList()) }
                        if (uri != null) {
                            player.setMediaItem(MediaItem.fromUri(uri))
                            player.prepare()
                            player.seekTo(pos)
                        } else {
                            player.prepare()
                        }
                        main.post { applyPreviewEffects() }
                    }
                    return
                }
                toast("Cannot play: ${error.errorCodeName}")
            }
        })
        return p
    }

    /**
     * Recreates the preview player after an export. Transformer and ExoPlayer
     * share process GL/codec resources; reusing the same instance can leave
     * playback (and its effect chain) broken once the export finishes.
     */
    private fun rebuildPlayer() {
        val uri = currentUri
        log("rebuilding preview player uri=$uri")
        runCatching { player.release() }
        player = buildPlayer()
        playerView.player = player
        recoveryAttempts = 0
        if (uri == null) {
            applyPreviewEffects()
            return
        }
        player.setMediaItem(MediaItem.fromUri(uri))
        applyPreviewEffects()
        main.removeCallbacks(previewRefresh)
        player.prepare()
        player.seekTo(startMs())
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

    private fun startMs(): Long = timeline.state.startUs / 1000
    private fun endMs(): Long = timeline.state.endUs / 1000

    private fun isFast(): Boolean = modeToggle.checkedButtonId == R.id.btnFast

    private fun updateModeHint() {
        modeHint.setText(
            when {
                edits.hasEffects -> R.string.mode_hint_locked
                isFast() -> R.string.mode_hint_fast
                else -> R.string.mode_hint_exact
            }
        )
    }

    /** Refreshes the adjust summary, Fast/Exact availability and the preview. */
    private fun updateAdjustUi() {
        val parts = edits.summary()
        adjustSummary.text =
            if (parts.isEmpty()) getString(R.string.no_adjustments) else parts.joinToString(" · ")
        val locked = edits.hasEffects
        modeToggle.findViewById<MaterialButton>(R.id.btnFast).isEnabled = !locked
        if (locked && isFast()) modeToggle.check(R.id.btnExact)
        updateModeHint()
        applyPreviewEffects()
    }

    private fun previewEffectList(e: Edits = edits): List<androidx.media3.common.Effect> {
        val list = ArrayList<androidx.media3.common.Effect>()
        val c = e.crop
        if (c.isCropped) {
            val n = c.ndc()
            list.add(androidx.media3.effect.Crop(n[0], n[1], n[2], n[3]))
        }
        if (e.normRotation != 0) {
            list.add(
                androidx.media3.effect.ScaleAndRotateTransformation.Builder()
                    .setRotationDegrees(e.normRotation.toFloat())
                    .build()
            )
        }
        if (list.isNotEmpty() && videoW > 0 && videoH > 0) {
            val (ow, oh) = Clips.outputSize(videoW, videoH, c, e.normRotation)
            list.add(
                androidx.media3.effect.Presentation.createForWidthAndHeight(
                    ow, oh, androidx.media3.effect.Presentation.LAYOUT_SCALE_TO_FIT
                )
            )
        }
        return list
    }

    private fun applyPreviewEffects(e: Edits = edits) {
        runCatching { player.setVideoEffects(previewEffectList(e)) }
            .onFailure { log("setVideoEffects failed: ${it.javaClass.simpleName}: ${it.message}") }
        player.volume = if (e.muted) 0f else e.volumePct.coerceIn(0, 100) / 100f
        // A paused player keeps showing the already-decoded frame; re-seek so
        // the new effect chain is rendered now rather than on next play.
        main.removeCallbacks(previewRefresh)
        main.postDelayed(previewRefresh, 120)
    }

    private var refreshSign = 1L

    /** Re-seeks the paused player so the current frame goes through the new effects. */
    private val previewRefresh = object : Runnable {
        override fun run() {
            if (!alive || player.isPlaying || currentUri == null) return
            if (player.playbackState == Player.STATE_IDLE) return
            val pos = player.currentPosition.coerceAtLeast(0)
            refreshSign = -refreshSign
            val upper = if (durationMs > 0) durationMs.toLong() else pos
            player.seekTo((pos + refreshSign).coerceIn(0L, upper))
        }
    }

    /**
     * Bottom sheet editing [draft] with live preview. Apply commits the draft,
     * Cancel (or dismissing the sheet) restores the committed [edits].
     */
    private fun showAdjustSheet(resetDraft: Boolean = true) {
        if (durationMs == 0) return
        if (resetDraft) draft = edits
        val sheet = BottomSheetDialog(this)
        val v = layoutInflater.inflate(R.layout.sheet_adjust, null)
        sheet.setContentView(v)
        val mute = v.findViewById<MaterialSwitch>(R.id.muteSwitch)
        val volLabel = v.findViewById<TextView>(R.id.volLabel)
        val volBar = v.findViewById<SeekBar>(R.id.volumeBar)
        val rotToggle = v.findViewById<MaterialButtonToggleGroup>(R.id.rotToggle)
        val cropToggle = v.findViewById<MaterialButtonToggleGroup>(R.id.cropToggle)
        val cancel = v.findViewById<MaterialButton>(R.id.sheetCancel)
        val apply = v.findViewById<MaterialButton>(R.id.sheetApply)
        val preview = v.findViewById<PlayerView>(R.id.sheetVideo)
        val overlay = v.findViewById<CropOverlayView>(R.id.sheetCrop)

        mute.isChecked = draft.muted
        volBar.progress = draft.volumePct
        volBar.isEnabled = !draft.muted
        volLabel.text = getString(R.string.volume_label, draft.volumePct)
        rotToggle.check(
            when (draft.normRotation) {
                90 -> R.id.btnRot90
                180 -> R.id.btnRot180
                270 -> R.id.btnRot270
                else -> R.id.btnRot0
            }
        )
        cropToggle.isSelectionRequired = false
        fun syncCropChips(preset: String) {
            when (preset) {
                CropPresets.R1x1 -> cropToggle.check(R.id.btnCrop1x1)
                CropPresets.R16x9 -> cropToggle.check(R.id.btnCrop16x9)
                CropPresets.R9x16 -> cropToggle.check(R.id.btnCrop9x16)
                CropPresets.R4x3 -> cropToggle.check(R.id.btnCrop4x3)
                CropPresets.NONE -> cropToggle.check(R.id.btnCropNone)
                else -> cropToggle.clearChecked()
            }
        }
        syncCropChips(draft.cropPreset)
        overlay.setup(videoW, videoH, draft.crop, CropPresets.aspectOf(draft.cropPreset))
        bindSheetPreview(preview)

        var committed = false

        fun previewDraft() = applyPreviewEffects(draft)

        mute.setOnCheckedChangeListener { _, checked ->
            draft = draft.copy(muted = checked)
            volBar.isEnabled = !checked
            previewDraft()
        }
        volBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                draft = draft.copy(volumePct = progress)
                volLabel.text = getString(R.string.volume_label, progress)
                previewDraft()
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        rotToggle.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val r = when (id) {
                R.id.btnRot90 -> 90
                R.id.btnRot180 -> 180
                R.id.btnRot270 -> 270
                else -> 0
            }
            draft = draft.copy(rotation = r)
            previewDraft()
        }
        cropToggle.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val preset = when (id) {
                R.id.btnCrop1x1 -> CropPresets.R1x1
                R.id.btnCrop16x9 -> CropPresets.R16x9
                R.id.btnCrop9x16 -> CropPresets.R9x16
                R.id.btnCrop4x3 -> CropPresets.R4x3
                else -> CropPresets.NONE
            }
            val rect = CropPresets.forPreset(preset, videoW, videoH)
            draft = draft.copy(crop = rect, cropPreset = preset)
            overlay.setup(videoW, videoH, rect, CropPresets.aspectOf(preset))
            previewDraft()
        }
        overlay.onChanged = { r ->
            val aspect = overlay.aspectRatio
            val preset = when {
                !r.isCropped -> CropPresets.NONE
                aspect != null && draft.cropPreset != CropPresets.NONE &&
                    draft.cropPreset != CropPresets.CUSTOM -> draft.cropPreset
                else -> CropPresets.CUSTOM
            }
            draft = draft.copy(crop = r, cropPreset = preset)
            if (preset == CropPresets.CUSTOM) cropToggle.clearChecked()
            else if (preset == CropPresets.NONE) cropToggle.check(R.id.btnCropNone)
            previewDraft()
        }
        cancel.setOnClickListener { sheet.dismiss() }
        apply.setOnClickListener {
            committed = true
            edits = draft
            sheet.dismiss()
            updateAdjustUi()
        }
        sheet.setOnDismissListener {
            releaseSheetPreview()
            if (!committed) applyPreviewEffects(edits)
        }
        sheet.show()
    }

    /** Small muted looping preview of the selection inside the adjust sheet. */
    private fun bindSheetPreview(pv: PlayerView) {
        releaseSheetPreview()
        val uri = currentUri ?: return
        val p = ExoPlayer.Builder(this).build()
        p.volume = 0f
        p.repeatMode = Player.REPEAT_MODE_ONE
        p.setMediaItem(
            MediaItem.Builder()
                .setUri(uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(startMs())
                        .setEndPositionMs(endMs())
                        .build()
                )
                .build()
        )
        pv.player = p
        sheetPlayer = p
        sheetPlayerView = pv
        p.prepare()
        p.playWhenReady = true
    }

    private fun releaseSheetPreview() {
        sheetPlayerView?.player = null
        sheetPlayerView = null
        sheetPlayer?.let { runCatching { it.release() } }
        sheetPlayer = null
    }

    private fun showEmptyState() {
        controls.visibility = View.GONE
        emptyState.visibility = View.VISIBLE
        playerView.useController = false
    }

    private fun showControls() {
        controls.visibility = View.VISIBLE
        emptyState.visibility = View.GONE
    }

    /** Clears anything left from earlier runs: temp clips and logs. App keeps no data. */
    private fun purgeSessionData() {
        runCatching {
            cacheDir?.listFiles()?.forEach { f ->
                if (f.isFile && (f.name.startsWith("out.") || f.name.startsWith("vid_") || f.name.startsWith("aud_"))) {
                    f.delete()
                }
            }
            File(cacheDir, "share").listFiles()?.forEach { runCatching { it.delete() } }
            File(filesDir, "vidclipper.log").delete()
            File(filesDir, "last-crash.txt").delete()
        }
    }

    private fun load(uri: Uri) {
        log("load $uri")
        io.execute {
            val name = queryName(uri)
            val dur = durationOf(uri)
            val (w, h) = sizeOf(uri)
            log("loaded name=$name dur=$dur size=${w}x$h")
            main.post {
                durationMs = dur
                videoW = w
                videoH = h
                currentUri = uri
                edits = Edits()
                draft = edits
                recoveryAttempts = 0
                trimButton.visibility = View.VISIBLE
                fileNameView.text = name
                showControls()
                trimButton.isEnabled = true
                playButton.isEnabled = true
                playbackBar.isEnabled = true
                playbackBar.max = dur
                timeline.state.reset(dur * 1000L)
                timeline.thumbs = emptyList()
                timeline.setPlayhead(0)
                timeline.invalidate()
                updateChip()
                requestThumbs(0, dur * 1000L, delayMs = 50)
                player.setMediaItem(MediaItem.fromUri(uri))
                player.prepare()
                player.seekTo(0)
                updateAdjustUi()
            }
        }
    }

    private fun sizeOf(uri: Uri): Pair<Int, Int> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(this, uri)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            Clips.displaySize(w, h, rot)
        } catch (_: Exception) {
            0 to 0
        } finally {
            runCatching { r.release() }
        }
    }

    private fun requestThumbs(windowStartUs: Long, windowEndUs: Long, delayMs: Long = 250) {
        thumbRun?.let { main.removeCallbacks(it) }
        val uri = currentUri ?: return
        val appCtx = applicationContext
        val r = Runnable {
            thumbIo.execute {
                val bmps = Thumbs.load(appCtx, uri, windowStartUs, windowEndUs, 10, 160, 90)
                main.post {
                    if (bmps.isNotEmpty()) {
                        timeline.thumbs = bmps
                        timeline.invalidate()
                    }
                }
            }
        }
        thumbRun = r
        main.postDelayed(r, delayMs)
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

    private fun updateChip() {
        val ms = (timeline.state.endUs - timeline.state.startUs) / 1000
        timeView.text = getString(R.string.selection, Clips.selectedLabel(ms))
    }

    /** Throttled preview seek so a fast drag doesn't cancel/restart ExoPlayer seeks. */
    private fun previewSeek(posMs: Long) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPreviewSeek < 60) return
        lastPreviewSeek = now
        player.seekTo(posMs)
    }

    private fun nudge(start: Boolean, deltaUs: Long) {
        val st = timeline.state
        if (start) st.dragStartTo(st.startUs + deltaUs) else st.dragEndTo(st.endUs + deltaUs)
        timeline.invalidate()
        updateChip()
        previewSeek((if (start) st.startUs else st.endUs) / 1000)
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle(R.string.app_name)
            .setMessage("VidClipper ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n\nMinimal video trimmer. Cuts are saved beside the original and nothing is kept between sessions.")
            .setPositiveButton("OK", null)
            .show()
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
        // Free the decoder/GL pipeline for the export; effects come back in resetUi.
        player.pause()
        runCatching { player.setVideoEffects(emptyList()) }
        progress.visibility = ProgressBar.VISIBLE
        progress.isIndeterminate = false
        progress.max = 100
        progress.progress = 0
        Trimmer.onProgress = { p -> main.post { if (busy) progress.progress = p } }
        val fast = isFast() && !edits.hasEffects
        val snapshot = edits
        log("trim start=$s end=$e fast=$fast edits=${snapshot.summary()}")
        io.execute {
            try {
                doTrim(uri, s, e, fast, snapshot)
            } catch (t: Throwable) {
                val sw = StringWriter()
                t.printStackTrace(PrintWriter(sw))
                log("trim failed: ${t.javaClass.simpleName}: ${t.message}\n$sw")
                val msg = "Trim failed: ${t.javaClass.simpleName}: ${t.message}"
                val trace = sw.toString()
                runCatching { pendingOut?.delete() }
                pendingOut = null
                pendingName = null
                main.post {
                    toast(msg)
                    showStackDialog("Trim failed", trace)
                    resetUi()
                }
            }
        }
    }

    private fun doTrim(uri: Uri, startMs: Long, endMs: Long, fast: Boolean, edits: Edits) {
        val inName = queryName(uri)
        val (base, ext) = Clips.splitName(inName)
        val outExt = Clips.outputExt(ext)

        val outCache = File(cacheDir, "out.$outExt")
        outCache.delete()
        trimmer(this, uri, outCache, startMs * 1000, endMs * 1000, outExt, fast, edits)
        log("doTrim: trimmer done out=${outCache.length()}b scheme=${uri.scheme}")

        when (uri.scheme) {
            "file" -> {
                val dir = File(uri.path ?: error("no path")).parentFile ?: error("no parent dir")
                val n = Clips.nextFreeNumber(base, ext) { File(dir, it).exists() }
                val f = File(dir, Clips.outputName(base, ext, n))
                outCache.copyTo(f, overwrite = true)
                log("saved ${f.name}")
                onSaved(f.name, Uri.fromFile(f), outCache)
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
                            writeToUri(outUri, outCache)
                            log("saved $name")
                            onSaved(name, outUri, outCache)
                            return
                        }
                    } catch (t: Throwable) {
                        log("direct save failed: ${t.message}")
                    }
                }
                if (mediaStoreSave(uri, outCache, base, ext)) return
                pendingOut = outCache
                pendingName = Clips.outputName(base, ext, 1)
                log("doTrim: launching save picker as $pendingName")
                main.post { createDoc.launch(Clips.outputName(base, ext, 1)) }
            }
        }
    }

    /**
     * Saves beside a MediaStore video (content://media/...) by inserting a new
     * entry into the same RELATIVE_PATH with the next free `_n` name, keeping
     * the extension intact and avoiding the provider's " (n)" auto-renames.
     */
    private fun mediaStoreSave(uri: Uri, outCache: File, base: String, ext: String): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return false
        if (uri.authority != "media") return false
        val collection = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val relPath: String
        try {
            var rp: String? = null
            contentResolver.query(
                uri,
                arrayOf(android.provider.MediaStore.MediaColumns.RELATIVE_PATH),
                null, null, null
            )?.use { c -> if (c.moveToFirst()) rp = c.getString(0) }
            relPath = rp?.takeIf { it.isNotEmpty() } ?: return false
            val taken = HashSet<String>()
            runCatching {
                contentResolver.query(
                    collection,
                    arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME),
                    android.provider.MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                    arrayOf(relPath),
                    null
                )?.use { c -> while (c.moveToNext()) c.getString(0)?.let { taken.add(it) } }
            }
            val n = Clips.nextFreeNumber(base, ext) { it in taken }
            val name = Clips.outputName(base, ext, n)
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, Clips.mimeOf(ext))
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val outUri = contentResolver.insert(collection, values) ?: return false
            try {
                contentResolver.openOutputStream(outUri, "w")?.use { out ->
                    outCache.inputStream().use { it.copyTo(out) }
                } ?: error("cannot write MediaStore entry")
                contentResolver.update(
                    outUri,
                    android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                    },
                    null, null
                )
                log("saved to MediaStore $relPath$name")
                onSaved(name, outUri, outCache)
                return true
            } catch (t: Throwable) {
                log("MediaStore save failed: ${t.javaClass.simpleName}: ${t.message}")
                runCatching { contentResolver.delete(outUri, null, null) }
                return false
            }
        } catch (t: Throwable) {
            log("MediaStore save error: ${t.javaClass.simpleName}: ${t.message}")
            return false
        }
    }

    private fun onSaved(name: String, uri: Uri?, tmp: File?) {
        runCatching { tmp?.delete() }
        lastSavedUri = uri
        lastSavedName = name
        main.post {
            resetUi()
            showSavedSnackbar(name, uri)
        }
    }

    private fun showSavedSnackbar(name: String, uri: Uri?) {
        val bar = Snackbar.make(findViewById(R.id.root), getString(R.string.saved, name), Snackbar.LENGTH_LONG)
        if (uri != null) {
            bar.setAction(R.string.open_action) { openSaved(uri, name) }
            val group = bar.view as? ViewGroup
            if (group != null) {
                val share = TextView(this).apply {
                    text = getString(R.string.share)
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD)
                    val pad = (16 * resources.displayMetrics.density).toInt()
                    setPadding(pad, pad, pad, pad)
                    setOnClickListener {
                        shareSaved(uri, name)
                        bar.dismiss()
                    }
                }
                group.addView(share)
            }
        }
        bar.show()
    }

    private fun shareableUri(uri: Uri): Uri {
        if (uri.scheme == "file") {
            return FileProvider.getUriForFile(this, "$packageName.files", File(uri.path!!))
        }
        // Tree URIs confuse external viewers (they show the raw document id);
        // hand out a plain document URI, and for MediaStore the media URI.
        val plain = runCatching { withoutTree(uri) }.getOrDefault(uri)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            runCatching { android.provider.MediaStore.getMediaUri(this, plain) }.getOrNull()?.let { return it }
        }
        return plain
    }

    /**
     * Copies the saved clip into cache/share/<name> so Open/Share hand out a
     * FileProvider URI with the real filename (some document providers report
     * only an opaque document id to receivers).
     */
    private fun shareCopy(uri: Uri, name: String): Uri? = runCatching {
        val dir = File(cacheDir, "share")
        if (!dir.exists()) dir.mkdirs()
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val dst = File(dir, name)
        val src: java.io.InputStream? =
            if (uri.scheme == "file") File(uri.path!!).inputStream() else contentResolver.openInputStream(uri)
        val input = src ?: error("cannot read $uri")
        input.use { i -> dst.outputStream().use { i.copyTo(it) } }
        FileProvider.getUriForFile(this, "$packageName.files", dst)
    }.onFailure { log("share copy failed: ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()

    private fun mimeFor(name: String): String = Clips.mimeOf(Clips.splitName(name).second)

    private fun openSaved(uri: Uri, name: String) {
        if (uri.scheme == "file") {
            startView(shareableUri(uri), name)
            return
        }
        io.execute {
            val u = shareCopy(uri, name)
            main.post { startView(u ?: runCatching { shareableUri(uri) }.getOrNull(), name) }
        }
    }

    private fun startView(u: Uri?, name: String) {
        if (u == null) { toast("No app to open"); return }
        runCatching {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(u, mimeFor(name))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }.onFailure { toast("No app to open") }
    }

    private fun shareSaved(uri: Uri, name: String) {
        if (uri.scheme == "file") {
            startShare(shareableUri(uri), name)
            return
        }
        io.execute {
            val u = shareCopy(uri, name)
            main.post { startShare(u ?: runCatching { shareableUri(uri) }.getOrNull(), name) }
        }
    }

    private fun startShare(u: Uri?, name: String) {
        if (u == null) { toast("Share failed"); return }
        runCatching {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND)
                        .setType(mimeFor(name))
                        .putExtra(Intent.EXTRA_STREAM, u)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    getString(R.string.share)
                )
            )
        }.onFailure { toast("Share failed") }
    }

    /** Drops the /tree/<treeId> part of a documents URI so it addresses the document directly. */
    internal fun withoutTree(uri: Uri): Uri {
        if (!uri.pathSegments.contains("tree")) return uri
        val auth = uri.authority ?: return uri
        val docId = DocumentsContract.getDocumentId(uri)
        return DocumentsContract.buildDocumentUri(auth, docId)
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
        val afterExport = busy
        busy = false
        trimButton.isEnabled = true
        progress.visibility = ProgressBar.GONE
        progress.isIndeterminate = true
        progress.progress = 0
        Trimmer.onProgress = null
        if (afterExport && currentUri != null) rebuildPlayer() else applyPreviewEffects()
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
        main.removeCallbacks(playbackPoll)
        main.removeCallbacks(previewRefresh)
        thumbRun?.let { main.removeCallbacks(it) }
        runCatching { pendingOut?.delete() }
        releaseSheetPreview()
        io.shutdownNow()
        thumbIo.shutdownNow()
        player.release()
    }

    private companion object {
        const val NUDGE_US = 100_000L
        val RECOVERABLE_ERRORS = setOf(
            "ERROR_CODE_DECODING_RESOURCES_RECLAIMED",
            "ERROR_CODE_TIMEOUT",
            "ERROR_CODE_DECODING_FAILED"
        )
    }
}
