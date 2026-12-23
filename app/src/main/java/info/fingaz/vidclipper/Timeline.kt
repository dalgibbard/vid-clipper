package info.fingaz.vidclipper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/** Pure timeline math: time<->screen mapping, handle clamping and the visible zoom window. */
class TimelineState {
    var durationUs: Long = 0L
        private set
    var startUs: Long = 0L
        private set
    var endUs: Long = 0L
        private set
    var viewStartUs: Long = 0L
        private set
    var viewEndUs: Long = 0L
        private set

    val minWindowUs: Long get() = MIN_WINDOW_US.coerceAtMost(durationUs.coerceAtLeast(1))

    fun reset(duration: Long) {
        durationUs = duration.coerceAtLeast(0)
        startUs = 0
        endUs = durationUs
        viewStartUs = 0
        viewEndUs = durationUs
    }

    fun isZoomed(): Boolean = durationUs > 0 && (viewEndUs - viewStartUs) < durationUs - 1

    fun usToX(us: Long): Float {
        val w = viewEndUs - viewStartUs
        if (w <= 0) return 0f
        return (us - viewStartUs).toFloat() / w
    }

    fun xToUs(xFrac: Float): Long {
        val w = viewEndUs - viewStartUs
        return (viewStartUs + w * xFrac.coerceIn(0f, 1f)).toLong()
    }

    fun setRange(s: Long, e: Long) {
        startUs = s.coerceIn(0, durationUs)
        endUs = e.coerceIn(0, durationUs)
        if (startUs > endUs) startUs = endUs
    }

    fun dragStartTo(us: Long) {
        startUs = us.coerceIn(0, (endUs - 1).coerceAtLeast(0))
    }

    fun dragEndTo(us: Long) {
        endUs = us.coerceIn((startUs + 1).coerceAtMost(durationUs), durationUs)
    }

    /** Multiplies the visible window by [scale] (>1 zooms in) around [focusFrac] of the width. */
    fun zoomAt(scale: Float, focusFrac: Float) {
        if (durationUs <= 0 || scale <= 0f) return
        val cur = (viewEndUs - viewStartUs).coerceAtLeast(1)
        val newW = (cur / scale).toLong().coerceIn(minWindowUs, durationUs)
        val f = focusFrac.coerceIn(0f, 1f)
        val focus = viewStartUs + (cur * f).toLong()
        var ns = focus - (newW * f).toLong()
        ns = ns.coerceIn(0, durationUs - newW)
        viewStartUs = ns
        viewEndUs = ns + newW
    }

    /** Pans the zoomed window by [dx] of its width. */
    fun panBy(dx: Float) {
        if (durationUs <= 0) return
        val w = viewEndUs - viewStartUs
        if (w >= durationUs) return
        var ns = viewStartUs + (w * dx).toLong()
        ns = ns.coerceIn(0, durationUs - w)
        viewStartUs = ns
        viewEndUs = ns + w
    }

    /** Restores a previously saved visible window (clamped). */
    fun setWindow(s: Long, e: Long) {
        if (durationUs <= 0) return
        var ws = s.coerceIn(0, durationUs)
        var we = e.coerceIn(0, durationUs)
        if (we <= ws) return
        if (we - ws < minWindowUs) we = (ws + minWindowUs).coerceAtMost(durationUs)
        if (we - ws < minWindowUs) ws = (we - minWindowUs).coerceAtLeast(0)
        viewStartUs = ws
        viewEndUs = we
    }

    /** Zooms a window around the start or end handle (long-press handle). */
    fun zoomToHandle(startHandle: Boolean, windowUs: Long = (durationUs / 6).coerceAtLeast(MIN_WINDOW_US)) {
        if (durationUs <= 0) return
        val w = windowUs.coerceIn(minWindowUs, durationUs)
        val center = if (startHandle) startUs else endUs
        var ns = center - w / 2
        ns = ns.coerceIn(0, durationUs - w)
        viewStartUs = ns
        viewEndUs = ns + w
    }

    companion object {
        const val MIN_WINDOW_US = 500_000L
    }
}

/**
 * Filmstrip trimmer: shows frame thumbnails with draggable start/end handles.
 * Pinch to zoom, drag on the strip to scrub (or pan when zoomed), long-press a
 * handle to jump into a zoomed window around it.
 */
class TimelineView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : View(ctx, attrs) {

    val state = TimelineState()
    var thumbs: List<Bitmap> = emptyList()
    var onRangeChanged: ((Long, Long, Boolean) -> Unit)? = null
    var onScrub: ((Long) -> Unit)? = null
    var onWindowChanged: ((Long, Long) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val handleSlop = 24f * density
    private val barW = 3f * density
    private val gripW = 8f * density
    private val gripH = 14f * density
    private val bgPaint = Paint().apply { color = 0xFF222222.toInt() }
    private val dimPaint = Paint().apply { color = 0x99000000.toInt() }
    private val accentPaint = Paint().apply { color = 0xFFB388FF.toInt(); isAntiAlias = true }
    private val playPaint = Paint().apply {
        color = Color.WHITE
        strokeWidth = 2f * density
        isAntiAlias = true
    }
    private val placeholderPaint = Paint().apply { color = 0xFF444444.toInt() }

    private var playheadUs = 0L
    private var mode = NONE
    private var lastX = 0f
    private var downX = 0f
    private var moved = false
    private var holdZoom = false
    private var preHoldStart = 0L
    private var preHoldEnd = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val longPress = Runnable {
        if (mode == MODE_START || mode == MODE_END) {
            preHoldStart = state.viewStartUs
            preHoldEnd = state.viewEndUs
            holdZoom = true
            state.zoomToHandle(mode == MODE_START)
            notifyWindow()
            invalidate()
        }
    }

    private val scaleDetector = ScaleGestureDetector(
        ctx,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                handler.removeCallbacks(longPress)
                mode = NONE
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (width <= 0) return false
                state.zoomAt(detector.scaleFactor, detector.focusX / width)
                notifyWindow()
                invalidate()
                return true
            }
        }
    )

    fun setPlayhead(us: Long) {
        if (playheadUs == us) return
        playheadUs = us
        invalidate()
    }

    fun setRange(s: Long, e: Long) {
        state.setRange(s, e)
        invalidate()
    }

    private fun notifyWindow() {
        onWindowChanged?.invoke(state.viewStartUs, state.viewEndUs)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.drawRoundRect(0f, 0f, w, h, 8f * density, 8f * density, bgPaint)
        val n = thumbs.size
        if (n > 0) {
            val slot = w / n
            for (i in 0 until n) {
                val dst = RectF(i * slot, 0f, (i + 1) * slot, h)
                canvas.drawBitmap(thumbs[i], null, dst, null)
            }
        } else {
            canvas.drawRect(0f, h / 2f - 1f, w, h / 2f + 1f, placeholderPaint)
        }
        if (state.durationUs > 0) {
            val sx = (state.usToX(state.startUs) * w).coerceIn(0f, w)
            val ex = (state.usToX(state.endUs) * w).coerceIn(0f, w)
            if (sx > 0f) canvas.drawRect(0f, 0f, sx, h, dimPaint)
            if (ex < w) canvas.drawRect(ex, 0f, w, h, dimPaint)
            drawHandle(canvas, sx, h)
            drawHandle(canvas, ex, h)
            val px = state.usToX(playheadUs) * w
            if (px >= 0f && px <= w) canvas.drawLine(px, 0f, px, h, playPaint)
        }
    }

    private fun drawHandle(canvas: Canvas, x: Float, h: Float) {
        canvas.drawRect(x - barW / 2f, 0f, x + barW / 2f, h, accentPaint)
        val cx = x.coerceIn(gripW, (width.toFloat() - gripW).coerceAtLeast(gripW))
        canvas.drawRoundRect(
            cx - gripW, h / 2f - gripH, cx + gripW, h / 2f + gripH,
            4f * density, 4f * density, accentPaint
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) return true
        val w = width.coerceAtLeast(1)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                lastX = event.x
                moved = false
                holdZoom = false
                val sx = state.usToX(state.startUs) * w
                val ex = state.usToX(state.endUs) * w
                val dStart = kotlin.math.abs(event.x - sx)
                val dEnd = kotlin.math.abs(event.x - ex)
                mode = when {
                    dStart <= handleSlop && dEnd <= handleSlop ->
                        if (dStart <= dEnd) MODE_START else MODE_END
                    dStart <= handleSlop -> MODE_START
                    dEnd <= handleSlop -> MODE_END
                    state.isZoomed() -> MODE_PAN
                    else -> MODE_SCRUB
                }
                if (mode == MODE_START || mode == MODE_END) {
                    handler.postDelayed(longPress, LONG_PRESS_MS)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                if (kotlin.math.abs(event.x - downX) > handleSlop / 2) {
                    moved = true
                    handler.removeCallbacks(longPress)
                }
                when (mode) {
                    MODE_START -> {
                        state.dragStartTo(state.xToUs(event.x / w))
                        onRangeChanged?.invoke(state.startUs, state.endUs, true)
                        invalidate()
                    }
                    MODE_END -> {
                        state.dragEndTo(state.xToUs(event.x / w))
                        onRangeChanged?.invoke(state.startUs, state.endUs, false)
                        invalidate()
                    }
                    MODE_PAN -> {
                        state.panBy(dx / w)
                        notifyWindow()
                        invalidate()
                    }
                    MODE_SCRUB -> {
                        moved = true
                        onScrub?.invoke(state.xToUs(event.x / w))
                    }
                }
                lastX = event.x
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                if (mode == MODE_SCRUB && !moved) {
                    onScrub?.invoke(state.xToUs(event.x / w))
                }
                if (holdZoom) {
                    holdZoom = false
                    state.setWindow(preHoldStart, preHoldEnd)
                    notifyWindow()
                    invalidate()
                }
                mode = NONE
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    companion object {
        private const val LONG_PRESS_MS = 400L
        private const val NONE = 0
        private const val MODE_START = 1
        private const val MODE_END = 2
        private const val MODE_PAN = 3
        private const val MODE_SCRUB = 4
    }
}
