package info.fingaz.vidclipper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CropOverlayTest {

    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun view(w: Int = 400, h: Int = 200): CropOverlayView {
        val v = CropOverlayView(ctx)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        v.layout(0, 0, w, h)
        return v
    }

    private fun ev(action: Int, x: Float, y: Float, t: Long) =
        MotionEvent.obtain(0, t, action, x, y, 0)

    @Test
    fun videoRectFitsAndCentresInsideView() {
        val v = view(400, 400)
        v.setup(1000, 500, CropRect.FULL, null)
        val r = v.videoRect()
        // 2:1 video in a 400x400 view -> height 200, centred vertically
        assertEquals(200f, r.height(), 0.5f)
        assertEquals(100f, r.top, 0.5f)
        assertEquals(300f, r.bottom, 0.5f)
        assertEquals(0f, r.left, 0.5f)
        assertEquals(400f, r.right, 0.5f)
    }

    @Test
    fun videoRectDegenerateBeforeSetup() {
        val v = view(400, 200)
        val r = v.videoRect()
        assertEquals(400f, r.width(), 0.5f)
        assertEquals(200f, r.height(), 0.5f)
        assertFalse(v.onTouchEvent(ev(MotionEvent.ACTION_DOWN, 10f, 10f, 0)))
        v.draw(Canvas(Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)))
    }

    @Test
    fun dragTopLeftHandleResizesRect() {
        val v = view()
        v.setup(1000, 500, CropRect.FULL, null)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 2f, 2f, 0))
        assertTrue(v.isDragging)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 100f, 50f, 10))
        assertEquals(0.25f, v.rect.left, 0.01f)
        assertEquals(0.25f, v.rect.top, 0.01f)
        assertEquals(1f, v.rect.right, 0.01f)
        assertEquals(1f, v.rect.bottom, 0.01f)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 100f, 50f, 20))
        assertFalse(v.isDragging)
    }

    @Test
    fun dragBottomRightAndCancel() {
        val v = view()
        v.setup(1000, 500, CropRect.FULL, null)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 398f, 198f, 0))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 200f, 100f, 10))
        assertEquals(0.5f, v.rect.right, 0.02f)
        assertEquals(0.5f, v.rect.bottom, 0.02f)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_CANCEL, 200f, 100f, 20))
        assertFalse(v.isDragging)
    }

    @Test
    fun aspectLockedDragKeepsPixelRatio() {
        val v = view()
        v.setup(1000, 500, CropRect.FULL, 1f)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 398f, 198f, 0))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 200f, 100f, 10))
        val r = v.rect
        assertEquals(1f, (r.width * 1000f) / (r.height * 500f), 0.05f)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 200f, 100f, 20))
    }

    @Test
    fun touchAwayFromHandlesDoesNothing() {
        val v = view()
        v.setup(1000, 500, CropRect.FULL, null)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 200f, 100f, 0))
        assertFalse(v.isDragging)
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 50f, 50f, 10))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 50f, 50f, 20))
        assertEquals(CropRect.FULL, v.rect)
    }

    @Test
    fun setupNormalizesAndDraws() {
        val v = view()
        v.setup(1000, 500, CropRect(0.5f, 0.5f, 0.1f, 0.1f), null)
        assertEquals(0.1f, v.rect.left, 0.01f)
        assertEquals(0.5f, v.rect.right, 0.01f)
        val bmp = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        assertTrue(v.performClick())
        assertEquals(40f, v.cropScreenRect().left, 1f)
    }
    @Test
    fun dragReportsChangedRect() {
        val v = view()
        v.setup(1000, 500, CropRect.FULL, null)
        var seen: CropRect? = null
        v.onChanged = { seen = it }
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 2f, 2f, 0))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 100f, 50f, 10))
        v.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, 100f, 50f, 20))
        assertEquals(0.25f, seen!!.left, 0.03f)
    }
}
