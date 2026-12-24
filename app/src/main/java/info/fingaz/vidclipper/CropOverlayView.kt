package info.fingaz.vidclipper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * Freeform / aspect-locked crop box drawn over the video preview. The video is
 * fitted (centred, no stretch) inside the view; [rect] is in normalized video
 * coordinates, so it maps 1:1 to [CropRect].
 */
class CropOverlayView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    var videoW = 0
        private set
    var videoH = 0
        private set
    var aspectRatio: Float? = null
        private set
    var rect: CropRect = CropRect.FULL
        private set

    /** Called after a drag changes the crop rectangle. */
    var onChanged: ((CropRect) -> Unit)? = null

    private var dragging = -1
    private var startRect = CropRect.FULL
    private val density = resources.displayMetrics.density
    private val handleRadius = 11f * density
    private val touchSlop = 26f * density

    val isDragging: Boolean get() = dragging >= 0

    fun setup(w: Int, h: Int, r: CropRect, aspect: Float?) {
        videoW = w
        videoH = h
        aspectRatio = aspect
        rect = r.normalized()
        dragging = -1
        invalidate()
    }

    /** Area of the view occupied by the fitted video. */
    fun videoRect(): RectF {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return RectF(0f, 0f, vw, vh)
        val scale = min(vw / videoW, vh / videoH)
        val w = videoW * scale
        val h = videoH * scale
        val l = (vw - w) / 2f
        val t = (vh - h) / 2f
        return RectF(l, t, l + w, t + h)
    }

    /** Screen-space rectangle of the current crop box. */
    fun cropScreenRect(): RectF {
        val v = videoRect()
        return RectF(
            v.left + rect.left * v.width(),
            v.top + rect.top * v.height(),
            v.left + rect.right * v.width(),
            v.top + rect.bottom * v.height()
        )
    }

    private fun corners(): Array<PointF> {
        val s = cropScreenRect()
        return arrayOf(
            PointF(s.left, s.top), PointF(s.right, s.top),
            PointF(s.right, s.bottom), PointF(s.left, s.bottom)
        )
    }

    private fun norm(x: Float, y: Float): Pair<Float, Float> {
        val v = videoRect()
        if (v.width() <= 0f || v.height() <= 0f) return 0.5f to 0.5f
        return ((x - v.left) / v.width()).coerceIn(0f, 1f) to ((y - v.top) / v.height()).coerceIn(0f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (videoW <= 0 || videoH <= 0) return
        val v = videoRect()
        val s = cropScreenRect()
        val dim = Paint().apply { color = 0xAA000000.toInt() }
        canvas.drawRect(v.left, v.top, v.right, s.top, dim)
        canvas.drawRect(v.left, s.bottom, v.right, v.bottom, dim)
        canvas.drawRect(v.left, s.top, s.left, s.bottom, dim)
        canvas.drawRect(s.right, s.top, v.right, s.bottom, dim)

        val border = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * density
            isAntiAlias = true
        }
        canvas.drawRect(s, border)

        val guide = Paint().apply {
            color = Color.WHITE
            alpha = 90
            strokeWidth = 1f * density
            style = Paint.Style.STROKE
        }
        for (i in 1..2) {
            val x = s.left + s.width() * i / 3f
            canvas.drawLine(x, s.top, x, s.bottom, guide)
            val y = s.top + s.height() * i / 3f
            canvas.drawLine(s.left, y, s.right, y, guide)
        }

        val knob = Paint().apply { color = Color.WHITE; isAntiAlias = true }
        for (p in corners()) canvas.drawCircle(p.x, p.y, handleRadius, knob)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (videoW <= 0 || videoH <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pts = corners()
                var best = -1
                var bestD = Float.MAX_VALUE
                for (i in pts.indices) {
                    val d = hypot(event.x - pts[i].x, event.y - pts[i].y)
                    if (d < bestD) { bestD = d; best = i }
                }
                if (bestD <= touchSlop) {
                    dragging = best
                    startRect = rect
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging >= 0) {
                    val (nx, ny) = norm(event.x, event.y)
                    rect = startRect.dragCorner(dragging, nx, ny, aspectRatio, videoW, videoH)
                    onChanged?.invoke(rect)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging >= 0) {
                    dragging = -1
                    performClick()
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
