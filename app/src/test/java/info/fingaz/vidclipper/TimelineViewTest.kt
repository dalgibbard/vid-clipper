package info.fingaz.vidclipper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TimelineViewTest {

    private fun view(): TimelineView {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val v = TimelineView(ctx)
        v.state.reset(10_000_000L)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY)
        )
        v.layout(0, 0, 400, 100)
        return v
    }

    private fun ev(action: Int, x: Float, downTime: Long = 0L, eventTime: Long = 0L): MotionEvent =
        MotionEvent.obtain(downTime, eventTime, action, x, 50f, 0)

    @Test
    fun drawsWithoutAndWithThumbnailsAndPlayhead() {
        val v = view()
        v.draw(Canvas())
        v.thumbs = listOf(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        v.setPlayhead(4_000_000L)
        v.setPlayhead(4_000_000L)
        v.setRange(1_000_000L, 5_000_000L)
        v.draw(Canvas())
        // zero-sized view exits early
        val empty = TimelineView(ApplicationProvider.getApplicationContext())
        empty.draw(Canvas())
    }

    @Test
    fun draggingStartHandleMovesStartAndReports() {
        val v = view()
        var draggedStart = false
        var reportedStart = -1L
        v.onRangeChanged = { s, _, isStart ->
            draggedStart = isStart
            reportedStart = s
        }
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 2f, 0L, 0L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 200f, 0L, 20L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 200f, 0L, 40L))
        assertTrue(draggedStart)
        assertTrue(reportedStart > 0L)
        assertEquals(reportedStart, v.state.startUs)
    }

    @Test
    fun draggingEndHandleMovesEndAndReports() {
        val v = view()
        var draggedStart = true
        v.onRangeChanged = { _, _, isStart -> draggedStart = isStart }
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 398f, 0L, 0L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 200f, 0L, 20L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 200f, 0L, 40L))
        assertFalse(draggedStart)
        assertTrue(v.state.endUs < 10_000_000L)
    }

    @Test
    fun scrubAndTapReportSeek() {
        val v = view()
        val seeks = mutableListOf<Long>()
        v.onScrub = { seeks += it }
        // tap
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 200f, 0L, 0L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 200f, 0L, 20L))
        assertEquals(1, seeks.size)
        assertEquals(5_000_000L, seeks[0])
        // drag scrubs on every move
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 180f, 100L, 100L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 220f, 100L, 120L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 220f, 100L, 140L))
        assertTrue(seeks.size >= 2)
        assertEquals(5_500_000L, seeks[seeks.size - 1])
    }

    @Test
    fun panWhenZoomedInvokesWindowChanged() {
        val v = view()
        v.state.zoomAt(4f, 0.5f)
        var windowCalls = 0
        v.onWindowChanged = { _, _ -> windowCalls++ }
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 200f, 0L, 0L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 240f, 0L, 20L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 240f, 0L, 40L))
        assertTrue(windowCalls > 0)
    }

    @Test
    fun longPressOnHandleZoomsWhileHeldAndRestoresOnRelease() {
        val v = view()
        var windowCalls = 0
        v.onWindowChanged = { _, _ -> windowCalls++ }
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 2f, 0L, 0L))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertTrue(v.state.isZoomed())
        assertTrue(windowCalls > 0)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 2f, 0L, 500L))
        assertFalse(v.state.isZoomed())
        assertEquals(0L, v.state.viewStartUs)
        assertEquals(10_000_000L, v.state.viewEndUs)
    }

    @Test
    fun moveCancelsLongPress() {
        val v = view()
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 2f, 0L, 0L))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 100f, 0L, 20L))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        // moved before the long press fired, so the window was not zoomed to the handle
        assertFalse(v.state.isZoomed())
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 100f, 0L, 600L))
    }

    @Test
    fun performClickWorks() {
        val v = view()
        assertTrue(v.performClick())
    }
}
