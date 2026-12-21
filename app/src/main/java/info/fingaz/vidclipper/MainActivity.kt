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
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Minimal video trimmer. Receives a video via ACTION_VIEW / ACTION_SEND from any
 * file manager, lets the user pick a range, and writes the cut back next to the
 * original as <name>_1.<ext> (incrementing on collision).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var videoView: VideoView
    private lateinit var fileNameView: TextView
    private lateinit var startBar: SeekBar
    private lateinit var endBar: SeekBar
    private lateinit var timeView: TextView
    private lateinit var fastCheck: CheckBox
    private lateinit var trimButton: Button
    private lateinit var progress: ProgressBar

    private var durationMs = 0
    private var sourceUri: Uri? = null
    private var busy = false
    private var pendingOut: File? = null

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        videoView = findViewById(R.id.video)
        fileNameView = findViewById(R.id.fileName)
        startBar = findViewById(R.id.startBar)
        endBar = findViewById(R.id.endBar)
        timeView = findViewById(R.id.time)
        fastCheck = findViewById(R.id.fast)
        trimButton = findViewById(R.id.trim)
        progress = findViewById(R.id.progress)

        startBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) {
                if (v > endBar.progress) endBar.progress = v
                updateTime()
                videoView.seekTo(v)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        endBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) {
                if (v < startBar.progress) startBar.progress = v
                updateTime()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })

        trimButton.setOnClickListener { startTrim() }

        val uri = intent.data
            ?: (if (intent.action == Intent.ACTION_SEND)
                intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri else null)
        if (uri == null) {
            fileNameView.text = getString(R.string.no_file)
            trimButton.isEnabled = false
        } else {
            load(uri)
        }
    }

    private fun load(uri: Uri) {
        sourceUri = uri
        io.execute {
            val name = queryName(uri)
            val dur = durationOf(uri)
            main.post {
                durationMs = dur
                fileNameView.text = name
                startBar.max = dur
                endBar.max = dur
                endBar.progress = dur
                updateTime()
                try {
                    videoView.setVideoURI(uri)
                    videoView.start()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun queryName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else uri.lastPathSegment ?: "video"
        } ?: (uri.lastPathSegment ?: "video")
    } catch (_: Exception) {
        uri.lastPathSegment ?: "video"
    }

    private fun durationOf(uri: Uri): Int = try {
        val r = MediaMetadataRetriever()
        r.setDataSource(this, uri)
        val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
        r.release()
        d
    } catch (_: Exception) {
        0
    }

    private fun updateTime() {
        val s = startBar.progress.toLong()
        val e = endBar.progress.toLong()
        timeView.text = getString(R.string.range, fmt(s), fmt(e), fmt(e - s))
    }

    private fun fmt(ms: Long): String =
        String.format(Locale.US, "%d:%06.3f", ms / 1000, (ms % 1000) / 1000.0)

    private fun startTrim() {
        val uri = sourceUri ?: return
        if (busy || durationMs == 0) return
        val s = startBar.progress.toLong()
        val e = endBar.progress.toLong()
        if (e - s < 100) {
            toast("Pick a longer range")
            return
        }
        busy = true
        trimButton.isEnabled = false
        progress.visibility = ProgressBar.VISIBLE
        val fast = fastCheck.isChecked
        io.execute {
            try {
                doTrim(uri, s, e, fast)
            } catch (t: Throwable) {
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
                main.post {
                    toast("Saved ${f.name}")
                    resetUi()
                }
            }
            else -> {
                val parent = treeParent(uri) ?: mediaParent(uri)
                if (parent == null) {
                    pendingOut = outCache
                    main.post { createDoc.launch("${base}_1.$outExt") }
                    return
                }
                val taken = childNames(parent)
                var n = 1
                lateinit var name: String
                do {
                    name = "${base}_$n.$outExt"
                    n++
                } while (name in taken)
                val outUri = DocumentsContract.createDocument(contentResolver, parent, mimeOf(ext), name)
                    ?: error("createDocument failed")
                contentResolver.openOutputStream(outUri)?.use { outCache.inputStream().copyTo(it) }
                    ?: error("cannot write $outUri")
                main.post {
                    toast("Saved $name")
                    resetUi()
                }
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
}
