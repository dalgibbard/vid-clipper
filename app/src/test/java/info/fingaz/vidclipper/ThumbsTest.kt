package info.fingaz.vidclipper

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThumbsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun rejectsInvalidCountOrSize() {
        val uri = Uri.fromFile(File.createTempFile("thumb", ".mp4"))
        assertTrue(Thumbs.load(ctx, uri, 0, 1_000_000, 0, 160, 90).isEmpty())
        assertTrue(Thumbs.load(ctx, uri, 0, 1_000_000, 4, 0, 90).isEmpty())
        assertTrue(Thumbs.load(ctx, uri, 0, 1_000_000, 4, 160, 0).isEmpty())
    }

    @Test
    fun unreadableUriReturnsEmptyList() {
        val garbage = File.createTempFile("thumb", ".mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val res = Thumbs.load(ctx, Uri.fromFile(garbage), 0, 1_000_000, 3, 160, 90)
        assertTrue(res.isEmpty())
    }
}
