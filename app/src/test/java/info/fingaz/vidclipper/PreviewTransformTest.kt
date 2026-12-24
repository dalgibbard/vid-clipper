package info.fingaz.vidclipper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewTransformTest {

    private fun assertPt(a: PreviewTransform.Affine, x: Float, y: Float, ex: Float, ey: Float) {
        assertEquals(ex, a.mapX(x, y), 0.5f)
        assertEquals(ey, a.mapY(x, y), 0.5f)
    }

    @Test
    fun identityWhenNoCropOrRotation() {
        assertNull(PreviewTransform.affine(1000, 500, 1000, 500, CropRect.FULL, 0))
        assertNull(PreviewTransform.affine(0, 500, 1000, 500, CropRect.FULL, 90))
        assertNull(PreviewTransform.affine(1000, 500, 0, 0, CropRect.FULL, 90))
    }

    @Test
    fun cropMapsRegionIntoViewWithLetterbox() {
        val m = PreviewTransform.affine(1000, 500, 1000, 500, CropRect(0f, 0f, 0.5f, 1f), 0)
        assertNotNull(m)
        // crop is 500x500 in a 1000x500 view -> 500x500 centred at x=250
        assertPt(m!!, 0f, 0f, 250f, 0f)
        assertPt(m, 500f, 0f, 750f, 0f)
        assertPt(m, 500f, 500f, 750f, 500f)
        assertPt(m, 0f, 500f, 250f, 500f)
    }

    @Test
    fun rotation90RotatesClockwiseAndFitsOutput() {
        val m = PreviewTransform.affine(1000, 500, 1000, 500, CropRect.FULL, 90)!!
        // output 500x1000 in 1000x500 view -> fit 0.5, 250x500 centred at x=375
        assertPt(m, 0f, 0f, 625f, 0f)
        assertPt(m, 1000f, 0f, 625f, 500f)
        assertPt(m, 1000f, 500f, 375f, 500f)
        assertPt(m, 0f, 500f, 375f, 0f)
    }

    @Test
    fun rotation180And270MapCorners() {
        val m180 = PreviewTransform.affine(1000, 500, 1000, 500, CropRect.FULL, 180)!!
        assertPt(m180, 0f, 0f, 1000f, 500f)
        assertPt(m180, 1000f, 500f, 0f, 0f)

        val m270 = PreviewTransform.affine(1000, 500, 1000, 500, CropRect.FULL, 270)!!
        // 270 clockwise: top-left goes to bottom-left of the fitted output
        assertPt(m270, 0f, 0f, 375f, 500f)
        assertPt(m270, 1000f, 0f, 375f, 0f)
        assertPt(m270, 0f, 500f, 625f, 500f)
    }

    @Test
    fun cropAndRotationCombine() {
        // left half of 1000x500 cropped (500x500), rotated 90 -> 500x500
        val m = PreviewTransform.affine(1000, 500, 1000, 500, CropRect(0f, 0f, 0.5f, 1f), 90)!!
        // full 500x500 output fits 1:1, centred at x=250
        assertPt(m, 0f, 0f, 750f, 0f)
        assertPt(m, 500f, 0f, 750f, 500f)
        assertPt(m, 500f, 500f, 250f, 500f)
        assertPt(m, 0f, 500f, 250f, 0f)
    }
}
