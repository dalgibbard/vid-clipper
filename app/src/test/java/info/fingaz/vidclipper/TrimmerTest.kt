package info.fingaz.vidclipper

import android.media.MediaMuxer
import org.junit.Assert.assertEquals
import org.junit.Test

class TrimmerTest {

    @Test
    fun webmMapsToWebmContainer() {
        assertEquals(MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM, Trimmer.muxType("webm"))
    }

    @Test
    fun otherExtensionsMapToMp4Container() {
        assertEquals(MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, Trimmer.muxType("mp4"))
        assertEquals(MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, Trimmer.muxType("mkv"))
        assertEquals(MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, Trimmer.muxType("mov"))
    }
}
