package info.fingaz.vidclipper

import kotlin.math.max
import kotlin.math.min

/** Normalized crop rectangle in source-frame coordinates (0..1, origin top-left). */
data class CropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {

    val width: Float get() = right - left
    val height: Float get() = bottom - top

    val isCropped: Boolean
        get() = left > EPS || top > EPS || right < 1f - EPS || bottom < 1f - EPS

    /** Coordinates for Media3's Crop(left, right, bottom, top), NDC with y pointing up. */
    fun ndc(): FloatArray = floatArrayOf(
        left * 2f - 1f,
        right * 2f - 1f,
        1f - bottom * 2f,
        1f - top * 2f
    )

    /** Clamps into the frame, fixes inverted edges and enforces the minimum size. */
    fun normalized(): CropRect {
        var l = left.coerceIn(0f, 1f)
        var t = top.coerceIn(0f, 1f)
        var r = right.coerceIn(0f, 1f)
        var b = bottom.coerceIn(0f, 1f)
        if (r < l) { val x = l; l = r; r = x }
        if (b < t) { val y = t; t = b; b = y }
        if (r - l < MIN) r = (l + MIN).coerceAtMost(1f)
        if (r - l < MIN) l = (r - MIN).coerceAtLeast(0f)
        if (b - t < MIN) b = (t + MIN).coerceAtMost(1f)
        if (b - t < MIN) t = (b - MIN).coerceAtLeast(0f)
        return CropRect(l, t, r, b)
    }

    /**
     * Moves one corner (0=top-left, 1=top-right, 2=bottom-right, 3=bottom-left)
     * to normalized ([x], [y]). With [aspect] (width/height in pixels) the
     * rectangle keeps that aspect ratio around the opposite corner.
     */
    fun dragCorner(
        corner: Int,
        x: Float,
        y: Float,
        aspect: Float? = null,
        videoW: Int = 0,
        videoH: Int = 0
    ): CropRect {
        val xn = x.coerceIn(0f, 1f)
        val yn = y.coerceIn(0f, 1f)
        val locked = aspect != null && aspect > 0f && videoW > 0 && videoH > 0
        if (!locked) {
            return when (corner) {
                0 -> CropRect(xn.coerceAtMost(right - MIN), yn.coerceAtMost(bottom - MIN), right, bottom)
                1 -> CropRect(left, yn.coerceAtMost(bottom - MIN), xn.coerceAtLeast(left + MIN), bottom)
                2 -> CropRect(left, top, xn.coerceAtLeast(left + MIN), yn.coerceAtLeast(top + MIN))
                else -> CropRect(xn.coerceAtMost(right - MIN), top, right, yn.coerceAtLeast(top + MIN))
            }.normalized()
        }
        return when (corner) {
            0 -> constrained(right, bottom, xn, yn, aspect!!, videoW, videoH, -1f, -1f)
            1 -> constrained(left, bottom, xn, yn, aspect!!, videoW, videoH, 1f, -1f)
            2 -> constrained(left, top, xn, yn, aspect!!, videoW, videoH, 1f, 1f)
            else -> constrained(right, top, xn, yn, aspect!!, videoW, videoH, -1f, 1f)
        }
    }

    private fun constrained(
        ax: Float, ay: Float, x: Float, y: Float,
        aspect: Float, videoW: Int, videoH: Int, sx: Float, sy: Float
    ): CropRect {
        val rn = aspect * videoH.toFloat() / videoW.toFloat() // normalized width/height
        val dx = max((x - ax) * sx, 0f)
        val dy = max((y - ay) * sy, 0f)
        var w = max(dx, dy * rn)
        var h = w / rn
        if (w < MIN) { w = MIN; h = w / rn }
        if (h < MIN) { h = MIN; w = h * rn }
        val availW = if (sx > 0) 1f - ax else ax
        val availH = if (sy > 0) 1f - ay else ay
        if (w > availW) { w = availW; h = w / rn }
        if (h > availH) { h = availH; w = h * rn }
        val x2 = ax + sx * w
        val y2 = ay + sy * h
        return CropRect(min(ax, x2), min(ay, y2), max(ax, x2), max(ay, y2)).normalized()
    }

    companion object {
        const val MIN = 0.05f
        private const val EPS = 0.0005f
        val FULL = CropRect(0f, 0f, 1f, 1f)

        /** Centred crop rectangle with the given pixel aspect ratio (width/height). */
        fun forAspect(videoW: Int, videoH: Int, aspect: Float): CropRect {
            if (videoW <= 0 || videoH <= 0 || aspect <= 0f) return FULL
            val rn = aspect * videoH.toFloat() / videoW.toFloat()
            val w: Float
            val h: Float
            if (rn >= 1f) { w = 1f; h = 1f / rn } else { w = rn; h = 1f }
            val l = (1f - w) / 2f
            val t = (1f - h) / 2f
            return CropRect(l, t, l + w, t + h).normalized()
        }
    }
}

/** Crop preset ids and their pixel aspect ratios (width/height). */
object CropPresets {
    const val NONE = "none"
    const val CUSTOM = "custom"
    const val R1x1 = "1:1"
    const val R16x9 = "16:9"
    const val R9x16 = "9:16"
    const val R4x3 = "4:3"

    val all = listOf(R1x1, R16x9, R9x16, R4x3)

    fun aspectOf(preset: String): Float? = when (preset) {
        R1x1 -> 1f
        R16x9 -> 16f / 9f
        R9x16 -> 9f / 16f
        R4x3 -> 4f / 3f
        else -> null
    }

    fun forPreset(preset: String, videoW: Int, videoH: Int): CropRect =
        aspectOf(preset)?.let { CropRect.forAspect(videoW, videoH, it) } ?: CropRect.FULL
}

/** User adjustments applied on top of the trim range. Any of these forces a re-encode. */
data class Edits(
    val muted: Boolean = false,
    val volumePct: Int = 100,
    val rotation: Int = 0,
    val crop: CropRect = CropRect.FULL,
    val cropPreset: String = CropPresets.NONE
) {
    val hasEffects: Boolean
        get() = muted || volumePct != 100 || normRotation != 0 || crop.isCropped

    val normRotation: Int get() = ((rotation % 360) + 360) % 360

    /** Linear gain; 0 when muted. */
    val gain: Float get() = if (muted) 0f else volumePct.coerceIn(0, 200) / 100f

    /** Short labels for the adjust summary line. */
    fun summary(): List<String> {
        val out = ArrayList<String>()
        if (muted) out.add("Mute") else if (volumePct != 100) out.add("$volumePct%")
        if (normRotation != 0) out.add("${normRotation}°")
        if (crop.isCropped) {
            out.add(if (cropPreset == CropPresets.NONE || cropPreset == CropPresets.CUSTOM) "Crop" else cropPreset)
        }
        return out
    }
}
