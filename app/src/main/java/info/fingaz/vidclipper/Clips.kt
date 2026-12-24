package info.fingaz.vidclipper

import java.util.Locale

/** Pure helpers behind the UI: naming, range clamping and time formatting. */
object Clips {

    /** Splits a display name into (base, lowercased extension); extension may be empty. */
    fun splitName(fileName: String): Pair<String, String> {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val base = fileName.substringBeforeLast('.', fileName)
        return base to ext
    }

    fun outputExt(ext: String): String = ext.ifEmpty { "mp4" }

    fun outputName(base: String, ext: String, n: Int): String = "${base}_$n.${outputExt(ext)}"

    /** Smallest n >= 1 for which outputName is not taken. */
    fun nextFreeNumber(base: String, ext: String, taken: (String) -> Boolean): Int {
        var n = 1
        while (taken(outputName(base, ext, n))) n++
        return n
    }

    fun mimeOf(ext: String): String = when (ext) {
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "3gp" -> "video/3gpp"
        "m4v" -> "video/x-m4v"
        else -> "video/mp4"
    }

    fun sec(v: Float): Long = (v * 1000).toLong()

    fun fmt(ms: Long): String =
        String.format(Locale.US, "%d:%06.3f", ms / 1000, (ms % 1000) / 1000.0)

    /** "2.4 s" style label for the selection chip. */
    fun selectedLabel(ms: Long): String =
        String.format(Locale.US, "%.1f s", ms.coerceAtLeast(0) / 1000.0)

    /** New end value after the start handle moved to [start]. */
    fun clampStart(start: Float, end: Float): Float = if (start > end) start else end

    /** New start value after the end handle moved to [end]. */
    fun clampEnd(end: Float, start: Float): Float = if (end < start) end else start

    /** Slider upper bound for a duration in ms; never 0 because Slider requires valueTo > valueFrom. */
    fun durationSec(durMs: Int): Float = (durMs / 1000f).coerceAtLeast(0.5f)

    /** [start,end] window (ms) for the trim sliders at a given zoom level (0=full, 100=tiny). */
    fun zoomWindow(durationMs: Long, zoomPct: Int, centerMs: Long): LongArray {
        if (durationMs <= 0) return longArrayOf(0, 0)
        val frac = (100 - zoomPct.coerceIn(0, 100)) / 100.0
        val w = (durationMs.toDouble() * frac).coerceAtLeast(1.0)
        var s = centerMs.toDouble() - w / 2.0
        var e = s + w
        if (s < 0) { s = 0.0; e = w }
        if (e > durationMs) { e = durationMs.toDouble(); s = durationMs.toDouble() - w }
        return longArrayOf(s.toLong(), e.toLong())
    }

    /**
     * Displayed pixel size once the container's rotation metadata is applied
     * (metadata rotation of 90/270 swaps width and height).
     */
    fun displaySize(width: Int, height: Int, rotationMeta: Int): Pair<Int, Int> {
        val r = ((rotationMeta % 360) + 360) % 360
        return if (r == 90 || r == 270) height to width else width to height
    }

    /**
     * Output pixel size for a source of [srcW]x[srcH] cropped to [crop] and
     * rotated clockwise by [rotation] degrees; even numbers, at least 2x2.
     */
    fun outputSize(srcW: Int, srcH: Int, crop: CropRect, rotation: Int): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return 0 to 0
        var w = (srcW * crop.width).toInt()
        var h = (srcH * crop.height).toInt()
        val r = ((rotation % 360) + 360) % 360
        if (r == 90 || r == 270) { val t = w; w = h; h = t }
        w = (w and 1.inv()).coerceAtLeast(2)
        h = (h and 1.inv()).coerceAtLeast(2)
        return w to h
    }

    /**
     * Parent folder id for a document id: "primary:Movies/clip.mp4" -> "primary:Movies",
     * "primary:clip.mp4" -> "primary:". Null when the id has no volume prefix.
     */
    fun parentTreeId(treeDocId: String): String? {
        if (!treeDocId.contains(':')) return null
        val idx = treeDocId.lastIndexOf('/')
        if (idx >= 0) 
            return treeDocId.substring(0, idx)
        val root = treeDocId.substring(0, treeDocId.indexOf(':') + 1)
        return if (root == ":") null else root
    }
}
