package info.fingaz.vidclipper

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Clip exporter backed by Media3 Transformer. Runs the export on the main
 * looper (Transformer requires a looper thread) and blocks the caller until it
 * finishes, polling progress every 200 ms.
 */
internal class TransformerClipExporter : ClipExporter {

    override fun export(
        ctx: Context,
        uri: Uri,
        out: File,
        startUs: Long,
        endUs: Long,
        fast: Boolean,
        onProgress: (Int) -> Unit
    ) {
        val main = Handler(Looper.getMainLooper())
        val latch = CountDownLatch(1)
        var error: Throwable? = null
        var transformer: Transformer? = null

        main.post {
            try {
                val item = MediaItem.Builder()
                    .setUri(uri)
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(startUs / 1000)
                            .setEndPositionMs(endUs / 1000)
                            .build()
                    )
                    .build()
                val edited = EditedMediaItem.Builder(item).build()
                val builder = Transformer.Builder(ctx)
                    .setLooper(Looper.getMainLooper())
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                if (fast) builder.experimentalSetTrimOptimizationEnabled(true)
                val t = builder
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            latch.countDown()
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exception: ExportException
                        ) {
                            error = exception
                            latch.countDown()
                        }
                    })
                    .build()
                transformer = t
                t.start(edited, out.absolutePath)

                val holder = ProgressHolder()
                val poll = object : Runnable {
                    override fun run() {
                        if (latch.count == 0L) return
                        if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress(holder.progress)
                        }
                        main.postDelayed(this, 200)
                    }
                }
                main.postDelayed(poll, 200)
            } catch (t: Throwable) {
                error = t
                latch.countDown()
            }
        }

        if (!latch.await(15, TimeUnit.MINUTES)) {
            main.post { runCatching { transformer?.cancel() } }
            throw IllegalStateException("export timed out after 15 minutes")
        }
        error?.let { throw it }
    }
}
