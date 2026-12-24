package info.fingaz.vidclipper

import android.graphics.Matrix
import kotlin.math.min

/**
 * Computes the TextureView transform that shows crop + rotation on ExoPlayer's
 * preview frames. Applying it in the view layer keeps the preview consistent
 * while paused and while playing, and avoids ExoPlayer's GL effect pipeline,
 * which in practice did not reliably render during playback.
 */
object PreviewTransform {

    /** x' = a*x + b*y + c, y' = d*x + e*y + f in view pixels. */
    data class Affine(
        val a: Float, val b: Float, val c: Float,
        val d: Float, val e: Float, val f: Float
    ) {
        fun mapX(x: Float, y: Float): Float = a * x + b * y + c
        fun mapY(x: Float, y: Float): Float = d * x + e * y + f
        fun toMatrix(): Matrix = Matrix().apply {
            setValues(floatArrayOf(a, b, c, d, e, f, 0f, 0f, 1f))
        }
    }

    /** Returns the view-space transform, or null when nothing needs changing. */
    fun affine(
        viewW: Int,
        viewH: Int,
        videoW: Int,
        videoH: Int,
        crop: CropRect,
        rotation: Int
    ): Affine? {
        val rot = Edits(rotation = rotation).normRotation
        val cropped = crop.isCropped
        if (!cropped && rot == 0) return null
        if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return null
        val c = if (cropped) crop.normalized() else CropRect.FULL
        val (ow, oh) = Clips.outputSize(videoW, videoH, c, rot)
        if (ow <= 0 || oh <= 0) return null

        // Fit the output frame (cropped + rotated aspect) inside the view,
        // centred, mirroring the exported file's layout.
        val fit = min(viewW.toFloat() / ow, viewH.toFloat() / oh)
        val fitW = ow * fit
        val fitH = oh * fit
        val ox = (viewW - fitW) / 2f
        val oy = (viewH - fitH) / 2f

        val cw = (c.right - c.left).coerceAtLeast(1e-4f)
        val ch = (c.bottom - c.top).coerceAtLeast(1e-4f)
        // Normalised crop coordinates as functions of view pixels.
        val p0 = 1f / (cw * viewW)
        val p1 = -c.left / cw
        val q0 = 1f / (ch * viewH)
        val q1 = -c.top / ch

        return when (rot) {
            90 -> Affine(
                0f, -fitW * q0, ox + fitW * (1f - q1),
                fitH * p0, 0f, oy + fitH * p1
            )
            180 -> Affine(
                -fitW * p0, 0f, ox + fitW * (1f - p1),
                0f, -fitH * q0, oy + fitH * (1f - q1)
            )
            270 -> Affine(
                0f, fitW * q0, ox + fitW * q1,
                -fitH * p0, 0f, oy + fitH * (1f - p1)
            )
            else -> Affine(
                fitW * p0, 0f, ox + fitW * p1,
                0f, fitH * q0, oy + fitH * q1
            )
        }
    }

    fun matrix(
        viewW: Int,
        viewH: Int,
        videoW: Int,
        videoH: Int,
        crop: CropRect,
        rotation: Int
    ): Matrix? = affine(viewW, viewH, videoW, videoH, crop, rotation)?.toMatrix()
}
