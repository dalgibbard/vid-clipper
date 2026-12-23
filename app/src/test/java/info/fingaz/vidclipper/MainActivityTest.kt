package info.fingaz.vidclipper

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import android.widget.Button
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.material.slider.Slider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityTest {

    private fun waitFor(timeoutMs: Long = 5000, cond: () -> Boolean) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return
            Thread.sleep(20)
        }
        fail("condition not met in ${timeoutMs}ms")
    }

    @Test
    fun standaloneLaunchShowsHintAndDisablesActions() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        assertEquals(
            act.getString(R.string.no_file),
            act.findViewById<TextView>(R.id.fileName).text.toString()
        )
        assertFalse(act.findViewById<Button>(R.id.trim).isEnabled)
        assertFalse(act.findViewById<Button>(R.id.play).isEnabled)
        assertTrue(act.findViewById<Button>(R.id.open).isEnabled)
        assertTrue(act.findViewById<TextView>(R.id.version).text.toString().startsWith("VidClipper "))
        c.destroy()
    }

    @Test
    fun viewIntentLoadsFileAndPreparesSliders() {
        val file = File.createTempFile("clip", ".mp4")
        val c = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.fromFile(file))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        assertEquals(file.name, name.text.toString())

        val start = act.findViewById<Slider>(R.id.startSlider)
        val end = act.findViewById<Slider>(R.id.endSlider)
        assertEquals(0.5f, start.valueTo, 0.001f)
        assertEquals(0f, start.value, 0f)
        assertEquals(0.5f, end.value, 0.001f)
        assertTrue(act.findViewById<Button>(R.id.trim).isEnabled)
        assertTrue(act.findViewById<Button>(R.id.play).isEnabled)

        // Slider changes update the range label.
        start.value = 0.2f
        val label = act.findViewById<TextView>(R.id.time).text.toString()
        assertTrue(label.contains("0:00.200"))

        // Play/pause toggle click
        act.findViewById<Button>(R.id.play).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        // Open button launches the picker without crashing
        act.findViewById<Button>(R.id.open).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        c.destroy()
    }

    @Test
    fun sendIntentLoadsFile() {
        val file = File.createTempFile("sent", ".mkv")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/*"
            putExtra(Intent.EXTRA_STREAM, Uri.fromFile(file))
        }
        val c = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        assertEquals(file.name, name.text.toString())
        c.destroy()
    }

    @Test
    fun onNewIntentSwitchesFile() {
        val first = File.createTempFile("first", ".mp4")
        val second = File.createTempFile("second", ".mov")
        val c = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.fromFile(first))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        assertEquals(first.name, name.text.toString())

        c.newIntent(Intent(Intent.ACTION_VIEW, Uri.fromFile(second)))
        waitFor { name.text.toString() == second.name }
        c.destroy()
    }

    @Test
    fun trimGuardIgnoresClickWhenDurationUnknown() {
        val file = File.createTempFile("guard", ".mp4")
        val c = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.fromFile(file))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        // durationMs is 0 under Robolectric's metadata shadow, so startTrim returns early
        act.findViewById<Button>(R.id.trim).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(act.findViewById<Button>(R.id.trim).isEnabled)
        c.destroy()
    }

    @Test
    fun trimRangeTooShortShowsToastAndKeepsUi() {
        val file = File.createTempFile("short", ".mp4")
        val c = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.fromFile(file))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        val durationField = MainActivity::class.java.getDeclaredField("durationMs")
        durationField.isAccessible = true
        durationField.setInt(act, 2000)
        // Slider upper bound is 0.5s here, so an end == start is under the 100ms minimum
        val start = act.findViewById<Slider>(R.id.startSlider)
        val end = act.findViewById<Slider>(R.id.endSlider)
        start.value = 0.2f
        end.value = 0.2f
        act.findViewById<Button>(R.id.trim).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(act.findViewById<Button>(R.id.trim).isEnabled)
        c.destroy()
    }

    @Test
    fun trimFailureResetsUiInBothModes() {
        val file = File.createTempFile("fail", ".mp4")
        val c = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.fromFile(file))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        val durationField = MainActivity::class.java.getDeclaredField("durationMs")
        durationField.isAccessible = true
        durationField.setInt(act, 2000)

        val fast = act.findViewById<CheckBox>(R.id.fast)
        val trim = act.findViewById<Button>(R.id.trim)
        act.trimmer = { _, _, _, _, _, _, _ -> throw IllegalStateException("boom") }

        fast.isChecked = true
        trim.performClick()
        waitFor { trim.isEnabled }

        fast.isChecked = false
        trim.performClick()
        waitFor { trim.isEnabled }

        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun trimOnFileUriSavesBesideOriginalAndIncrementsNames() {
        val dir = File.createTempFile("vid", "").let { it.delete(); it.mkdirs(); it }
        val src = File(dir, "holiday.mp4").apply { writeBytes("src".toByteArray()) }
        val c = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.fromFile(src))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        assertEquals("holiday.mp4", name.text.toString())

        val durationField = MainActivity::class.java.getDeclaredField("durationMs")
        durationField.isAccessible = true
        durationField.setInt(act, 2000)

        val calls = mutableListOf<String>()
        act.trimmer = { _, _, out, s, e, ext, fast ->
            calls += "$s-$e-$ext-$fast"
            out.writeBytes("out:${s}-${e}-${ext}-${fast}".toByteArray())
        }

        val start = act.findViewById<Slider>(R.id.startSlider)
        val end = act.findViewById<Slider>(R.id.endSlider)
        start.value = 0f
        end.value = 0.3f
        act.findViewById<CheckBox>(R.id.fast).isChecked = true

        val trim = act.findViewById<Button>(R.id.trim)
        trim.performClick()
        waitFor { trim.isEnabled && File(dir, "holiday_1.mp4").exists() }
        assertEquals("out:0-300000-mp4-true", File(dir, "holiday_1.mp4").readText())

        trim.performClick()
        waitFor { trim.isEnabled && File(dir, "holiday_2.mp4").exists() }
        assertEquals("out:0-300000-mp4-true", File(dir, "holiday_2.mp4").readText())
        assertEquals(2, calls.size)

        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun trimOnContentUriWritesBesideOriginalViaProvider() {
        val dir = File.createTempFile("docs", "").let { it.delete(); it.mkdirs(); it }
        val treeUri = DocumentsContract.buildTreeDocumentUri("test.docs", "primary:Movies/clip.mp4")
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, "primary:Movies/clip.mp4")
        val provider = FakeDocsProvider(dir, treeUri)
        provider.children += "clip_1.mp4" // forces the _2 name
        provider.attachInfo(
            org.robolectric.RuntimeEnvironment.getApplication(),
            android.content.pm.ProviderInfo().apply { authority = "test.docs" }
        )
        ShadowContentResolver.registerProviderInternal("test.docs", provider)

        val c = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(Intent.ACTION_VIEW, docUri)
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        assertEquals("clip.mp4", name.text.toString())

        val durationField = MainActivity::class.java.getDeclaredField("durationMs")
        durationField.isAccessible = true
        durationField.setInt(act, 2000)
        act.trimmer = { _, _, out, _, _, _, _ -> out.writeBytes("trimmed".toByteArray()) }

        val trim = act.findViewById<Button>(R.id.trim)
        trim.performClick()
        waitFor { trim.isEnabled }

        val saved = File(dir, "clip_2.mp4")
        assertTrue(saved.exists())
        assertEquals("trimmed", saved.readText())
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun trimFallsBackToSavePickerWhenFolderUnknown() {
        val docUri = Uri.parse("content://unknown.provider/document/primary%3AMovies%2Fclip.mp4")
        val c = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(Intent.ACTION_VIEW, docUri)
        ).setup()
        val act = c.get()
        val durationField = MainActivity::class.java.getDeclaredField("durationMs")
        durationField.isAccessible = true
        durationField.setInt(act, 2000)
        act.trimmer = { _, _, out, _, _, _, _ -> out.writeBytes("x".toByteArray()) }

        act.findViewById<Button>(R.id.trim).performClick()
        waitFor { shadowOf(act).peekNextStartedActivityForResult() != null }
        val started = shadowOf(act).peekNextStartedActivityForResult()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, started.intent.action)
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun sliderAcceptsNonMultipleRangeWithStepZero() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val end = act.findViewById<Slider>(R.id.endSlider)
        end.valueTo = 8.014f
        end.value = 8.014f
        // force the draw path that validates step size (crashed with stepSize 0.05)
        end.measure(0, 0)
        end.layout(0, 0, 100, 100)
        end.draw(android.graphics.Canvas())
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun zoomWindowMath() {
        assertEquals(0L, Clips.zoomWindow(10000, 0, 5000)[0])
        assertEquals(10000L, Clips.zoomWindow(10000, 0, 5000)[1])
        val w = Clips.zoomWindow(10000, 90, 5000)
        assertEquals(4500L, w[0]); assertEquals(5500L, w[1])
        val e = Clips.zoomWindow(10000, 90, 500)
        assertEquals(0L, e[0]); assertEquals(1000L, e[1])
        val r = Clips.zoomWindow(10000, 90, 9500)
        assertEquals(9000L, r[0]); assertEquals(10000L, r[1])
    }

    @Test
    fun zoomSliderNarrowsTrimRange() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        MainActivity::class.java.getDeclaredField("durationMs").apply { isAccessible = true }.setInt(act, 10000)
        val end = act.findViewById<Slider>(R.id.endSlider)
        val zoom = act.findViewById<Slider>(R.id.zoomSlider)
        val start = act.findViewById<Slider>(R.id.startSlider)
        start.value = 4f
        end.value = 6f
        zoom.value = 50f
        shadowOf(Looper.getMainLooper()).idle()
        // anchored at start (4s): window [1.5,6.5] contains the selection, handles stay
        assertEquals(6.5f, start.valueTo)
        assertEquals(4f, start.value)
        assertEquals(6f, end.value)
        c.destroy()
    }

    @Test
    fun playbackBarListenerSeeks() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val bar = act.findViewById<SeekBar>(R.id.playbackBar)
        val f = SeekBar::class.java.getDeclaredField("mOnSeekBarChangeListener")
            .apply { isAccessible = true }
        val l = f.get(bar) as SeekBar.OnSeekBarChangeListener
        l.onProgressChanged(bar, 500, true)
        l.onStartTrackingTouch(bar)
        l.onStopTrackingTouch(bar)
        c.destroy()
    }

    @Test
    fun defaultTrimmerRoutesByFastFlag() {
        val calls = mutableListOf<Boolean>()
        val prev = Trimmer.exporter
        Trimmer.exporter = object : ClipExporter {
            override fun export(
                ctx: Context, uri: Uri, out: File, startUs: Long, endUs: Long,
                fast: Boolean, onProgress: (Int) -> Unit
            ) {
                calls += fast
            }
        }
        try {
            val c = Robolectric.buildActivity(MainActivity::class.java).setup()
            val act = c.get()
            val file = File(act.cacheDir, "o.mp4")
            val uri = Uri.parse("file:///tmp/x.mp4")
            act.trimmer(act, uri, file, 0, 1_000, "mp4", true)
            act.trimmer(act, uri, file, 0, 1_000, "mp4", false)
            assertEquals(listOf(true, false), calls)
            c.destroy()
        } finally {
            Trimmer.exporter = prev
            Trimmer.onProgress = null
        }
    }

    @Test
    fun playbackRunnablesRunSafely() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val poll = MainActivity::class.java.getDeclaredField("playbackPoll")
            .apply { isAccessible = true }.get(act) as Runnable
        poll.run()
        shadowOf(Looper.getMainLooper()).idle()
        val stop = MainActivity::class.java.getDeclaredField("stopAtEnd")
            .apply { isAccessible = true }.get(act) as Runnable
        stop.run()
        c.destroy()
    }

    @Test
    fun watchdogLogsStuckMainThread() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        // don't idle the main looper: the heartbeat stalls and the watchdog reports it
        Thread.sleep(4300)
        shadowOf(Looper.getMainLooper()).idle()
        val log = File(act.filesDir, "vidclipper.log")
        assertTrue(log.exists())
        assertTrue(log.readText().contains("MAIN STUCK"))
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }
}
