package info.fingaz.vidclipper

import android.content.Context
import android.net.Uri
import java.io.File

/** Exports the [startUs, endUs) range of [uri] to [out], reporting 0..100 progress. */
internal interface ClipExporter {
    fun export(
        ctx: Context,
        uri: Uri,
        out: File,
        startUs: Long,
        endUs: Long,
        fast: Boolean,
        edits: Edits,
        onProgress: (Int) -> Unit
    )
}

/**
 * Trim facade over Media3 Transformer.
 *
 * fast     = transmux/trim optimization (no re-encode, keyframe-aligned, quick).
 * reencode = full decode + encode (frame-accurate; can cut on any frame).
 *
 * Any [Edits] effect (mute, volume, rotation, crop) forces a re-encode.
 */
object Trimmer {

    /** Optional progress callback (0..100) for the current export. */
    @Volatile
    var onProgress: ((Int) -> Unit)? = null

    internal var exporter: ClipExporter = TransformerClipExporter()

    fun fastCut(
        ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, ext: String,
        edits: Edits = Edits()
    ) = run(ctx, inUri, outFile, startUs, endUs, fast = true, edits = edits)

    fun reencode(
        ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, ext: String,
        edits: Edits = Edits()
    ) = run(ctx, inUri, outFile, startUs, endUs, fast = false, edits = edits)

    private fun run(
        ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, fast: Boolean, edits: Edits
    ) {
        val cb: (Int) -> Unit = { p -> onProgress?.invoke(p) }
        exporter.export(ctx, inUri, outFile, startUs, endUs, fast && !edits.hasEffects, edits, cb)
        cb(100)
    }
}
