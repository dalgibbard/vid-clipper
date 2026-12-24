package info.fingaz.vidclipper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditsTest {

    private fun assertRect(r: CropRect, l: Float, t: Float, ri: Float, b: Float) {
        assertEquals(l, r.left, 1e-3f)
        assertEquals(t, r.top, 1e-3f)
        assertEquals(ri, r.right, 1e-3f)
        assertEquals(b, r.bottom, 1e-3f)
    }

    @Test
    fun fullRectIsNotCropped() {
        assertFalse(CropRect.FULL.isCropped)
        assertTrue(CropRect(0.1f, 0f, 1f, 1f).isCropped)
        assertTrue(CropRect(0f, 0f, 0.9f, 1f).isCropped)
    }

    @Test
    fun normalizedClampsFixesInversionAndMinimum() {
        assertRect(CropRect(-0.5f, -1f, 2f, 3f).normalized(), 0f, 0f, 1f, 1f)
        assertRect(CropRect(0.8f, 0.8f, 0.2f, 0.2f).normalized(), 0.2f, 0.2f, 0.8f, 0.8f)
        val tiny = CropRect(0.5f, 0.5f, 0.51f, 0.51f).normalized()
        assertTrue(tiny.width >= CropRect.MIN - 1e-3f)
        assertTrue(tiny.height >= CropRect.MIN - 1e-3f)
        val edge = CropRect(1f, 1f, 1f, 1f).normalized()
        assertTrue(edge.left <= 0.951f)
        assertTrue(edge.top <= 0.951f)
    }

    @Test
    fun ndcMapsFullAndQuarterTopLeft() {
        val f = CropRect.FULL.ndc()
        assertEquals(-1f, f[0], 1e-4f)
        assertEquals(1f, f[1], 1e-4f)
        assertEquals(-1f, f[2], 1e-4f)
        assertEquals(1f, f[3], 1e-4f)
        val q = CropRect(0f, 0f, 0.5f, 0.5f).ndc()
        assertEquals(-1f, q[0], 1e-4f) // left
        assertEquals(0f, q[1], 1e-4f)  // right
        assertEquals(0f, q[2], 1e-4f)  // bottom
        assertEquals(1f, q[3], 1e-4f)  // top
    }

    @Test
    fun ndcMapsOffCentreCrop() {
        val n = CropRect(0.25f, 0.75f, 0.75f, 1f).ndc()
        assertEquals(-0.5f, n[0], 1e-4f)
        assertEquals(0.5f, n[1], 1e-4f)
        assertEquals(-1f, n[2], 1e-4f) // bottom edge at 1.0 -> -1
        assertEquals(-0.5f, n[3], 1e-4f) // top edge at 0.75 -> -0.5
    }

    @Test
    fun forAspectSquaresAndWidescreens() {
        // 1:1 on a 1920x1080 frame -> full height, centred width 1080/1920
        val sq = CropRect.forAspect(1920, 1080, 1f)
        assertRect(sq, 0.21875f, 0f, 0.78125f, 1f)
        // 16:9 on a 16:9 frame -> no crop
        val wide = CropRect.forAspect(1920, 1080, 16f / 9f)
        assertRect(wide, 0f, 0f, 1f, 1f)
        assertFalse(wide.isCropped)
        // 16:9 on a portrait 1080x1920 frame -> full width, letterbox band
        val band = CropRect.forAspect(1080, 1920, 16f / 9f)
        assertEquals(0f, band.left, 1e-3f)
        assertEquals(1f, band.right, 1e-3f)
        assertEquals(1080f * 9f / 16f / 1920f, band.height, 1e-3f)
        // degenerate inputs -> full
        assertEquals(CropRect.FULL, CropRect.forAspect(0, 0, 1.5f))
        assertEquals(CropRect.FULL, CropRect.forAspect(100, 100, 0f))
    }

    @Test
    fun dragFreeformCorners() {
        val full = CropRect.FULL
        assertRect(full.dragCorner(0, 0.2f, 0.1f), 0.2f, 0.1f, 1f, 1f)
        assertRect(full.dragCorner(1, 0.8f, 0.3f), 0f, 0.3f, 0.8f, 1f)
        assertRect(full.dragCorner(2, 0.6f, 0.7f), 0f, 0f, 0.6f, 0.7f)
        assertRect(full.dragCorner(3, 0.1f, 0.6f), 0.1f, 0f, 1f, 0.6f)
        // cannot invert: dragged past the opposite corner keeps the minimum size
        val r = full.dragCorner(0, 1f, 1f)
        assertTrue(r.width >= CropRect.MIN - 1e-3f)
        assertTrue(r.height >= CropRect.MIN - 1e-3f)
        // dragging outside the frame clamps
        assertRect(full.dragCorner(2, 5f, 5f), 0f, 0f, 1f, 1f)
    }

    @Test
    fun dragAspectLockedKeepsRatio() {
        // 1000x500 frame, square lock: rn = 0.5 (normalized w/h)
        val r = CropRect.FULL.dragCorner(2, 0.2f, 0.2f, aspect = 1f, videoW = 1000, videoH = 500)
        assertRect(r, 0f, 0f, 0.2f, 0.4f)
        assertEquals(1f, (r.width * 1000) / (r.height * 500), 1e-2f)
        // growing past the frame stops at the shorter edge, ratio intact
        val big = CropRect.FULL.dragCorner(2, 1f, 1f, aspect = 1f, videoW = 1000, videoH = 500)
        assertEquals(1f, big.bottom, 1e-3f)
        assertEquals(0.5f, big.right, 1e-3f)
        // top-left from full: anchors at bottom-right
        val tl = CropRect.FULL.dragCorner(0, 0.6f, 0.5f, aspect = 1f, videoW = 1000, videoH = 500)
        assertEquals(1f, tl.right, 1e-3f)
        assertEquals(1f, tl.bottom, 1e-3f)
        assertEquals(1f, (tl.width * 1000) / (tl.height * 500), 1e-2f)
        // zero drag keeps the minimum size with the ratio
        val min = CropRect.FULL.dragCorner(2, 0f, 0f, aspect = 1f, videoW = 1000, videoH = 500)
        assertTrue(min.width >= CropRect.MIN - 1e-3f)
        assertEquals(1f, (min.width * 1000) / (min.height * 500), 1e-2f)
    }

    @Test
    fun presetsExposeAspectsAndRects() {
        assertEquals(1f, CropPresets.aspectOf("1:1")!!, 1e-4f)
        assertEquals(16f / 9f, CropPresets.aspectOf("16:9")!!, 1e-4f)
        assertEquals(9f / 16f, CropPresets.aspectOf("9:16")!!, 1e-4f)
        assertEquals(4f / 3f, CropPresets.aspectOf("4:3")!!, 1e-4f)
        assertEquals(null, CropPresets.aspectOf("none"))
        assertEquals(null, CropPresets.aspectOf("custom"))
        assertEquals(CropRect.FULL, CropPresets.forPreset("none", 1920, 1080))
        assertEquals(0.5f, CropPresets.forPreset("1:1", 1000, 500).width, 1e-3f)
        assertEquals(4, CropPresets.all.size)
    }

    @Test
    fun editsHasEffectsAndGain() {
        assertFalse(Edits().hasEffects)
        assertEquals(1f, Edits().gain, 1e-4f)
        assertTrue(Edits(muted = true).hasEffects)
        assertEquals(0f, Edits(muted = true).gain, 1e-4f)
        assertTrue(Edits(volumePct = 150).hasEffects)
        assertEquals(1.5f, Edits(volumePct = 150).gain, 1e-4f)
        assertEquals(0f, Edits(volumePct = 0).gain, 1e-4f)
        assertEquals(2f, Edits(volumePct = 999).gain, 1e-4f)
        assertTrue(Edits(rotation = 90).hasEffects)
        assertFalse(Edits(rotation = 360).hasEffects)
        assertEquals(270, Edits(rotation = -90).normRotation)
        assertTrue(Edits(crop = CropRect(0f, 0f, 0.5f, 1f)).hasEffects)
    }

    @Test
    fun editsSummaryLabels() {
        assertEquals(emptyList<String>(), Edits().summary())
        assertEquals(listOf("Mute"), Edits(muted = true, volumePct = 40).summary())
        assertEquals(listOf("120%"), Edits(volumePct = 120).summary())
        assertEquals(listOf("90°"), Edits(rotation = 90).summary())
        assertEquals(listOf("1:1"), Edits(crop = CropRect(0f, 0f, 0.5f, 1f), cropPreset = "1:1").summary())
        assertEquals(listOf("Crop"), Edits(crop = CropRect(0f, 0f, 0.5f, 1f), cropPreset = "custom").summary())
        assertEquals(
            listOf("Mute", "180°", "16:9"),
            Edits(muted = true, rotation = 180, crop = CropRect(0f, 0.1f, 1f, 0.9f), cropPreset = "16:9").summary()
        )
    }

    @Test
    fun displayAndOutputSizeMath() {
        assertEquals(1080 to 1920, Clips.displaySize(1920, 1080, 90))
        assertEquals(1080 to 1920, Clips.displaySize(1920, 1080, 270))
        assertEquals(1920 to 1080, Clips.displaySize(1920, 1080, 180))
        assertEquals(1920 to 1080, Clips.displaySize(1920, 1080, 0))
        assertEquals(1920 to 1080, Clips.outputSize(1920, 1080, CropRect.FULL, 0))
        assertEquals(960 to 540, Clips.outputSize(1920, 1080, CropRect(0f, 0f, 0.5f, 0.5f), 0))
        assertEquals(540 to 960, Clips.outputSize(1920, 1080, CropRect(0f, 0f, 0.5f, 0.5f), 90))
        // always even and at least 2x2
        val (ow, oh) = Clips.outputSize(101, 101, CropRect.FULL, 0)
        assertEquals(0, ow % 2)
        assertEquals(0, oh % 2)
        assertEquals(0 to 0, Clips.outputSize(0, 0, CropRect.FULL, 0))
        assertEquals(2 to 2, Clips.outputSize(4, 4, CropRect(0f, 0f, 0.05f, 0.05f), 0))
    }
}
