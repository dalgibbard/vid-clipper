package info.fingaz.vidclipper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipsTest {

    @Test
    fun splitNameReturnsBaseAndLowercasedExt() {
        assertEquals("clip" to "mp4", Clips.splitName("clip.mp4"))
        assertEquals("CLIP" to "mkv", Clips.splitName("CLIP.MKV"))
        assertEquals("my.video" to "mov", Clips.splitName("my.video.mov"))
    }

    @Test
    fun splitNameHandlesMissingExt() {
        assertEquals("clip" to "", Clips.splitName("clip"))
        assertEquals("" to "mp4", Clips.splitName(".mp4"))
    }

    @Test
    fun outputExtFallsBackToMp4() {
        assertEquals("mp4", Clips.outputExt(""))
        assertEquals("mkv", Clips.outputExt("mkv"))
    }

    @Test
    fun outputNameAppendsCounter() {
        assertEquals("clip_1.mp4", Clips.outputName("clip", "mp4", 1))
        assertEquals("clip_12.mov", Clips.outputName("clip", "mov", 12))
        assertEquals("clip_3.mp4", Clips.outputName("clip", "", 3))
    }

    @Test
    fun nextFreeNumberStartsAtOne() {
        assertEquals(1, Clips.nextFreeNumber("clip", "mp4") { false })
    }

    @Test
    fun nextFreeNumberSkipsExisting() {
        val taken = setOf("clip_1.mp4", "clip_2.mp4", "clip_4.mp4")
        assertEquals(3, Clips.nextFreeNumber("clip", "mp4") { it in taken })
    }

    @Test
    fun nextFreeNumberKeepsGoingPastGap() {
        val taken = setOf("clip_1.mp4")
        assertEquals(2, Clips.nextFreeNumber("clip", "mp4") { it in taken })
    }

    @Test
    fun mimeOfKnownExtensions() {
        assertEquals("video/x-matroska", Clips.mimeOf("mkv"))
        assertEquals("video/quicktime", Clips.mimeOf("mov"))
        assertEquals("video/webm", Clips.mimeOf("webm"))
        assertEquals("video/3gpp", Clips.mimeOf("3gp"))
        assertEquals("video/x-m4v", Clips.mimeOf("m4v"))
    }

    @Test
    fun mimeOfUnknownDefaultsToMp4() {
        assertEquals("video/mp4", Clips.mimeOf("mp4"))
        assertEquals("video/mp4", Clips.mimeOf("avi"))
        assertEquals("video/mp4", Clips.mimeOf(""))
    }

    @Test
    fun secConvertsToMillis() {
        assertEquals(0L, Clips.sec(0f))
        assertEquals(2500L, Clips.sec(2.5f))
        assertEquals(1234L, Clips.sec(1.234f))
    }

    @Test
    fun fmtFormatsMinutesSecondsMillis() {
        assertEquals("0:00.000", Clips.fmt(0))
        assertEquals("0:00.500", Clips.fmt(500))
        assertEquals("12:00.500", Clips.fmt(12_500))
        assertEquals("61:00.250", Clips.fmt(61_250))
    }

    @Test
    fun clampStartPushesEndForward() {
        assertEquals(5f, Clips.clampStart(5f, 2f), 0f)
    }

    @Test
    fun clampStartLeavesEndAloneWhenValid() {
        assertEquals(8f, Clips.clampStart(5f, 8f), 0f)
    }

    @Test
    fun clampEndPushesStartBackward() {
        assertEquals(1f, Clips.clampEnd(1f, 2f), 0f)
    }

    @Test
    fun clampEndLeavesStartAloneWhenValid() {
        assertEquals(2f, Clips.clampEnd(5f, 2f), 0f)
    }

    @Test
    fun durationSecFloorsAtHalfSecond() {
        assertEquals(0.5f, Clips.durationSec(0), 0f)
        assertEquals(0.5f, Clips.durationSec(200), 0f)
        assertEquals(12.5f, Clips.durationSec(12_500), 0f)
    }

    @Test
    fun selectedLabelFormatsSeconds() {
        assertEquals("0.0 s", Clips.selectedLabel(0))
        assertEquals("2.4 s", Clips.selectedLabel(2_400))
        assertEquals("0.0 s", Clips.selectedLabel(-500))
    }

    @Test
    fun parentTreeIdNestedPath() {
        assertEquals("primary:Movies", Clips.parentTreeId("primary:Movies/clip.mp4"))
        assertEquals("primary:Movies/2024", Clips.parentTreeId("primary:Movies/2024/clip.mp4"))
    }

    @Test
    fun parentTreeIdRootLevelFile() {
        assertEquals("primary:", Clips.parentTreeId("primary:clip.mp4"))
    }

    @Test
    fun parentTreeIdRejectsMissingVolume() {
        assertNull(Clips.parentTreeId("clip.mp4"))
        assertNull(Clips.parentTreeId(""))
        assertNull(Clips.parentTreeId(":clip.mp4"))
    }
}
