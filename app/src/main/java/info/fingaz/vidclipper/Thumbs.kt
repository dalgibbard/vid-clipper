package info.fingaz.vidclipper

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build

/** Loads small filmstrip thumbnails for a time window. Returns [] if unavailable. */
internal object Thumbs {
    fun load(
        ctx: Context,
        uri: Uri,
        windowStartUs: Long,
        windowEndUs: Long,
        count: Int,
        w: Int,
        h: Int
    ): List<Bitmap> {
        if (count <= 0 || w <= 0 || h <= 0) return emptyList()
        val out = ArrayList<Bitmap>(count)
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            val span = (windowEndUs - windowStartUs).coerceAtLeast(1)
            for (i in 0 until count) {
                val t = windowStartUs + span * (2L * i + 1L) / (2L * count)
                frameAt(r, t, w, h)?.let { out += it }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { r.release() }
        }
        return out
    }

    private fun frameAt(r: MediaMetadataRetriever, tUs: Long, w: Int, h: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
        } else {
            r.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?.let { Bitmap.createScaledBitmap(it, w, h, true) }
        }
    } catch (_: Throwable) {
        null
    }
}
