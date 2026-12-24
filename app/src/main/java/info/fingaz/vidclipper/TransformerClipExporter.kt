package info.fingaz.vidclipper

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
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
@OptIn(UnstableApi::class)
internal class TransformerClipExporter : ClipExporter {

    override fun export(
        ctx: Context,
        uri: Uri,
        out: File,
        startUs: Long,
        endUs: Long,
        fast: Boolean,
        edits: Edits,
        onProgress: (Int) -> Unit
    ) {
        val main = Handler(Looper.getMainLooper())
        val latch = CountDownLatch(1)
        var error: Throwable? = null
        var transformer: Transformer? = null
        val useFast = fast && !edits.hasEffects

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
                val editedBuilder = EditedMediaItem.Builder(item)
                if (edits.muted) {
                    editedBuilder.setRemoveAudio(true)
                }
                val audioProcs: List<AudioProcessor> =
                    if (!edits.muted && edits.volumePct != 100) {
                        listOf(GainAudioProcessor(edits.volumePct / 100f))
                    } else emptyList()
                val videoEffects = buildVideoEffects(ctx, uri, edits)
                if (audioProcs.isNotEmpty() || videoEffects.isNotEmpty()) {
                    editedBuilder.setEffects(Effects(audioProcs, videoEffects))
                }
                val edited = editedBuilder.build()
                val builder = Transformer.Builder(ctx)
                    .setLooper(Looper.getMainLooper())
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                if (useFast) builder.experimentalSetTrimOptimizationEnabled(true)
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

    /** Media3 effect chain for rotation and crop (empty when neither is requested). */
    internal fun buildVideoEffects(ctx: Context, uri: Uri, edits: Edits): List<Effect> {
        val list = ArrayList<Effect>()
        val c = edits.crop
        if (c.isCropped) {
            val n = c.ndc()
            list.add(Crop(n[0], n[1], n[2], n[3]))
        }
        if (edits.normRotation != 0) {
            list.add(
                ScaleAndRotateTransformation.Builder()
                    .setRotationDegrees(edits.normRotation.toFloat())
                    .build()
            )
        }
        if (list.isNotEmpty()) {
            val (sw, sh) = sourceDisplaySize(ctx, uri)
            if (sw > 0 && sh > 0) {
                val (ow, oh) = Clips.outputSize(sw, sh, c, edits.normRotation)
                list.add(Presentation.createForWidthAndHeight(ow, oh, Presentation.LAYOUT_SCALE_TO_FIT))
            }
        }
        return list
    }

    private fun sourceDisplaySize(ctx: Context, uri: Uri): Pair<Int, Int> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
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
}
