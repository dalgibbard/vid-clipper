package info.fingaz.vidclipper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineStateTest {

    private fun state(durationUs: Long = 10_000_000L) = TimelineState().apply { reset(durationUs) }

    @Test
    fun resetSelectsEverythingAndFullWindow() {
        val s = state()
        assertEquals(0L, s.startUs)
        assertEquals(10_000_000L, s.endUs)
        assertEquals(0L, s.viewStartUs)
        assertEquals(10_000_000L, s.viewEndUs)
        assertFalse(s.isZoomed())
    }

    @Test
    fun resetWithZeroDurationIsSafe() {
        val s = TimelineState().apply { reset(0) }
        assertEquals(0L, s.endUs)
        assertEquals(0f, s.usToX(0))
        assertEquals(0L, s.xToUs(0.5f))
        s.zoomAt(2f, 0.5f)
        s.panBy(0.5f)
        s.zoomToHandle(true)
    }

    @Test
    fun usToXAndXToUsRoundTrip() {
        val s = state()
        assertEquals(0f, s.usToX(0), 0.0001f)
        assertEquals(1f, s.usToX(10_000_000L), 0.0001f)
        assertEquals(0.5f, s.usToX(5_000_000L), 0.0001f)
        assertEquals(5_000_000L, s.xToUs(0.5f))
        assertEquals(0L, s.xToUs(-1f))
        assertEquals(10_000_000L, s.xToUs(2f))
    }

    @Test
    fun setRangeClampsAndOrders() {
        val s = state()
        s.setRange(3_000_000L, 7_000_000L)
        assertEquals(3_000_000L, s.startUs)
        assertEquals(7_000_000L, s.endUs)
        s.setRange(9_000_000L, 2_000_000L)
        assertEquals(2_000_000L, s.startUs)
        assertEquals(2_000_000L, s.endUs)
        s.setRange(-5L, 99_000_000L)
        assertEquals(0L, s.startUs)
        assertEquals(10_000_000L, s.endUs)
    }

    @Test
    fun dragStartCannotCrossEnd() {
        val s = state()
        s.setRange(4_000_000L, 6_000_000L)
        s.dragStartTo(8_000_000L)
        assertEquals(5_999_999L, s.startUs)
        s.dragStartTo(-1_000L)
        assertEquals(0L, s.startUs)
    }

    @Test
    fun dragEndCannotCrossStart() {
        val s = state()
        s.setRange(4_000_000L, 6_000_000L)
        s.dragEndTo(1_000_000L)
        assertEquals(4_000_001L, s.endUs)
        s.dragEndTo(50_000_000L)
        assertEquals(10_000_000L, s.endUs)
    }

    @Test
    fun zoomAtCentresOnFocusAndClamps() {
        val s = state()
        s.zoomAt(2f, 0.5f)
        assertTrue(s.isZoomed())
        assertEquals(5_000_000L, s.viewEndUs - s.viewStartUs)
        assertEquals(2_500_000L, s.viewStartUs)
        assertEquals(7_500_000L, s.viewEndUs)

        s.zoomAt(100f, 0f)
        assertEquals(TimelineState.MIN_WINDOW_US, s.viewEndUs - s.viewStartUs)
        assertEquals(2_500_000L, s.viewStartUs)

        s.zoomAt(0.001f, 0.5f)
        assertEquals(0L, s.viewStartUs)
        assertEquals(10_000_000L, s.viewEndUs)
        assertFalse(s.isZoomed())
    }

    @Test
    fun zoomAtIgnoresBadInput() {
        val s = state()
        s.zoomAt(0f, 0.5f)
        s.zoomAt(-2f, 0.5f)
        assertFalse(s.isZoomed())
        val z = TimelineState().apply { reset(0) }
        z.zoomAt(2f, 0.5f)
    }

    @Test
    fun panMovesWindowWithinBounds() {
        val s = state()
        s.zoomAt(4f, 0.5f)
        val w = s.viewEndUs - s.viewStartUs
        s.panBy(0.25f)
        assertEquals(w, s.viewEndUs - s.viewStartUs)
        s.panBy(10f)
        assertEquals(10_000_000L, s.viewEndUs)
        s.panBy(-10f)
        assertEquals(0L, s.viewStartUs)
    }

    @Test
    fun panDoesNothingWhenNotZoomed() {
        val s = state()
        s.panBy(0.5f)
        assertEquals(0L, s.viewStartUs)
        assertEquals(10_000_000L, s.viewEndUs)
        val z = TimelineState().apply { reset(0) }
        z.panBy(0.5f)
    }

    @Test
    fun setWindowClampsAndEnforcesMinimum() {
        val s = state()
        s.setWindow(2_000_000L, 4_000_000L)
        assertEquals(2_000_000L, s.viewStartUs)
        assertEquals(4_000_000L, s.viewEndUs)
        s.setWindow(3_000_000L, 3_000_000L) // empty window ignored
        assertEquals(4_000_000L, s.viewEndUs)
        s.setWindow(-1_000_000L, 100_000_000L)
        assertEquals(0L, s.viewStartUs)
        assertEquals(10_000_000L, s.viewEndUs)
        s.setWindow(1_000_000L, 1_100_000L) // tiny window grows to minimum
        assertEquals(TimelineState.MIN_WINDOW_US, s.viewEndUs - s.viewStartUs)
        val z = TimelineState().apply { reset(0) }
        z.setWindow(0, 1)
    }

    @Test
    fun zoomToHandleCentresOnStartOrEnd() {
        val s = state()
        s.setRange(4_000_000L, 6_000_000L)
        s.zoomToHandle(true)
        assertTrue(s.isZoomed())
        assertTrue(s.viewStartUs <= 4_000_000L && s.viewEndUs >= 4_000_000L)
        s.zoomToHandle(false, 2_000_000L)
        assertEquals(2_000_000L, s.viewEndUs - s.viewStartUs)
        assertTrue(s.viewStartUs <= 6_000_000L && s.viewEndUs >= 6_000_000L)
    }
}
