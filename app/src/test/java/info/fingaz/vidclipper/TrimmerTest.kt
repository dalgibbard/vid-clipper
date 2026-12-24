package info.fingaz.vidclipper

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrimmerTest {

    private class RecordingExporter(var fail: Throwable? = null) : ClipExporter {
        var fast: Boolean? = null
        var startUs = -1L
        var endUs = -1L
        override fun export(
            ctx: Context,
            uri: Uri,
            out: File,
            startUs: Long,
            endUs: Long,
            fast: Boolean,
            edits: Edits,
            onProgress: (Int) -> Unit
        ) {
            this.fast = fast
            this.startUs = startUs
            this.endUs = endUs
            onProgress(10)
            onProgress(50)
            fail?.let { throw it }
        }
    }

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val uri: Uri = Uri.parse("file:///tmp/x.mp4")
    private val out: File = File.createTempFile("trimtest", ".mp4")

    @After
    fun reset() {
        Trimmer.exporter = TransformerClipExporter()
        Trimmer.onProgress = null
    }

    @Test
    fun fastCutRoutesToExporterAndReportsProgress() {
        val rec = RecordingExporter()
        Trimmer.exporter = rec
        val seen = mutableListOf<Int>()
        Trimmer.onProgress = { seen += it }

        Trimmer.fastCut(ctx, uri, out, 1_000, 2_000, "mp4")

        assertEquals(true, rec.fast)
        assertEquals(1_000L, rec.startUs)
        assertEquals(2_000L, rec.endUs)
        assertEquals(listOf(10, 50, 100), seen)
    }

    @Test
    fun reencodeRoutesToExporter() {
        val rec = RecordingExporter()
        Trimmer.exporter = rec

        Trimmer.reencode(ctx, uri, out, 3_000, 9_000, "mp4")

        assertEquals(false, rec.fast)
        assertEquals(3_000L, rec.startUs)
        assertEquals(9_000L, rec.endUs)
    }

    @Test
    fun progressCallbackMayBeNull() {
        Trimmer.exporter = RecordingExporter()
        Trimmer.onProgress = null
        Trimmer.fastCut(ctx, uri, out, 0, 1_000, "mp4")
        assertNull(Trimmer.onProgress)
    }

    @Test
    fun exportErrorsPropagate() {
        val rec = RecordingExporter(fail = IllegalStateException("boom"))
        Trimmer.exporter = rec
        val t = runCatching { Trimmer.reencode(ctx, uri, out, 0, 1_000, "mp4") }.exceptionOrNull()
        assertEquals("boom", t?.message)
    }
}
