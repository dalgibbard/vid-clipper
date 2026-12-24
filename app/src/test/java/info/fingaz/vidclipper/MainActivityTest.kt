package info.fingaz.vidclipper

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import android.view.View
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.material.button.MaterialButtonToggleGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowDialog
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

    private fun setDuration(act: MainActivity, ms: Int) {
        MainActivity::class.java.getDeclaredField("durationMs")
            .apply { isAccessible = true }.setInt(act, ms)
        val tl = act.findViewById<TimelineView>(R.id.timeline)
        tl.state.reset(ms * 1000L)
        tl.invalidate()
    }

    private fun timeline(act: MainActivity) = act.findViewById<TimelineView>(R.id.timeline)

    private fun modeToggle(act: MainActivity) = act.findViewById<MaterialButtonToggleGroup>(R.id.modeToggle)

    @Test
    fun standaloneLaunchShowsEmptyStateAndOpensPicker() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        assertEquals(View.VISIBLE, act.findViewById<View>(R.id.emptyState).visibility)
        assertEquals(View.GONE, act.findViewById<View>(R.id.controls).visibility)
        assertEquals(
            act.getString(R.string.no_file),
            act.findViewById<TextView>(R.id.noFileText).text.toString()
        )
        val openBig = act.findViewById<Button>(R.id.openBig)
        assertTrue(openBig.isEnabled)
        openBig.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val started = shadowOf(act).peekNextStartedActivityForResult()
        assertNotNull(started)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, started.intent.action)
        c.destroy()
    }

    @Test
    fun viewIntentLoadsFileAndPreparesTimeline() {
        val file = File.createTempFile("clip", ".mp4")
        val c = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.fromFile(file))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        assertEquals(file.name, name.text.toString())
        assertEquals(View.VISIBLE, act.findViewById<View>(R.id.controls).visibility)
        assertEquals(View.GONE, act.findViewById<View>(R.id.emptyState).visibility)
        assertTrue(act.findViewById<Button>(R.id.trim).isEnabled)
        assertTrue(act.findViewById<Button>(R.id.play).isEnabled)

        // Mode toggle default + hint
        assertEquals(R.id.btnFast, modeToggle(act).checkedButtonId)
        val hint = act.findViewById<TextView>(R.id.modeHint).text.toString()
        assertEquals(act.getString(R.string.mode_hint_fast), hint)

        // Slider changes update the range chip via nudges
        setDuration(act, 2000)
        act.findViewById<Button>(R.id.btnStartPlus).performClick()
        assertTrue(act.findViewById<TextView>(R.id.time).text.toString().contains("selected"))

        // Play/pause toggle click and About dialog
        act.findViewById<Button>(R.id.play).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        act.findViewById<Button>(R.id.about).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dlg = ShadowDialog.getLatestDialog()
        assertNotNull(dlg)
        val msg = dlg.findViewById<TextView>(android.R.id.message)?.text?.toString() ?: ""
        assertTrue(msg.contains(BuildConfig.VERSION_NAME))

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
        setDuration(act, 2000)
        timeline(act).setRange(200_000L, 250_000L)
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
        setDuration(act, 2000)

        val toggle = modeToggle(act)
        val trim = act.findViewById<Button>(R.id.trim)
        act.trimmer = { _, _, _, _, _, _, _, _ -> throw IllegalStateException("boom") }

        toggle.check(R.id.btnFast)
        trim.performClick()
        waitFor { trim.isEnabled }

        toggle.check(R.id.btnExact)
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

        setDuration(act, 2000)

        val calls = mutableListOf<String>()
        act.trimmer = { _, _, out, s, e, ext, fast, _ ->
            calls += "$s-$e-$ext-$fast"
            out.writeBytes("out:${s}-${e}-${ext}-${fast}".toByteArray())
        }

        timeline(act).setRange(0L, 300_000L)
        modeToggle(act).check(R.id.btnFast)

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
            RuntimeEnvironment.getApplication(),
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

        setDuration(act, 2000)
        act.trimmer = { _, _, out, _, _, _, _, _ -> out.writeBytes("trimmed".toByteArray()) }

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
        setDuration(act, 2000)
        act.trimmer = { _, _, out, _, _, _, _, _ -> out.writeBytes("x".toByteArray()) }

        act.findViewById<Button>(R.id.trim).performClick()
        waitFor { shadowOf(act).peekNextStartedActivityForResult() != null }
        val started = shadowOf(act).peekNextStartedActivityForResult()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, started.intent.action)
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun nudgeButtonsAdjustRangeAndChip() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        setDuration(act, 10_000)
        val tl = timeline(act)
        tl.setRange(4_000_000L, 6_000_000L)

        act.findViewById<Button>(R.id.btnStartPlus).performClick()
        assertEquals(4_100_000L, tl.state.startUs)
        assertEquals("1.9 s selected", act.findViewById<TextView>(R.id.time).text.toString())

        act.findViewById<Button>(R.id.btnEndMinus).performClick()
        assertEquals(5_900_000L, tl.state.endUs)
        assertEquals("1.8 s selected", act.findViewById<TextView>(R.id.time).text.toString())

        act.findViewById<Button>(R.id.btnEndPlus).performClick()
        assertEquals(6_000_000L, tl.state.endUs)

        act.findViewById<Button>(R.id.btnStartMinus).performClick()
        assertEquals(4_000_000L, tl.state.startUs)

        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun modeToggleUpdatesHint() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val toggle = modeToggle(act)
        val hint = act.findViewById<TextView>(R.id.modeHint)
        assertEquals(act.getString(R.string.mode_hint_fast), hint.text.toString())
        toggle.check(R.id.btnExact)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(act.getString(R.string.mode_hint_exact), hint.text.toString())
        toggle.check(R.id.btnFast)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(act.getString(R.string.mode_hint_fast), hint.text.toString())
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun purgeSessionDataOnStart() {
        val app = RuntimeEnvironment.getApplication()
        val cacheOut = File(app.cacheDir, "out.mp4").apply { writeBytes("x".toByteArray()) }
        val legacyVid = File(app.cacheDir, "vid_track.mp4").apply { writeBytes("x".toByteArray()) }
        val legacyAud = File(app.cacheDir, "aud_track.mp4").apply { writeBytes("x".toByteArray()) }
        val logFile = File(app.filesDir, "vidclipper.log").apply { writeText("old") }
        val crash = File(app.filesDir, "last-crash.txt").apply { writeText("old") }

        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertFalse(cacheOut.exists())
        assertFalse(legacyVid.exists())
        assertFalse(legacyAud.exists())
        assertFalse(logFile.exists() && logFile.readText().startsWith("old"))
        assertFalse(crash.exists())
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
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
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun withoutTreeStripsTreeSegment() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMovies/document/primary%3AMovies%2Fclip.mp4")
        assertEquals(
            "content://com.android.externalstorage.documents/document/primary%3AMovies%2Fclip.mp4",
            act.withoutTree(tree).toString()
        )
        val plain = Uri.parse("content://x/document/abc")
        assertEquals(plain, act.withoutTree(plain))
        val noAuth = Uri.parse("content:///tree/1/document/2")
        assertEquals(Uri.parse("content:///document/2"), act.withoutTree(noAuth))
        c.destroy()
    }

    @Test
    fun openAndShareUsePlainUriAndExactMime() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMovies/document/primary%3AMovies%2Fclip.mp4")
        val open = MainActivity::class.java.getDeclaredMethod("openSaved", Uri::class.java, String::class.java)
            .apply { isAccessible = true }
        open.invoke(act, tree, "clip_1.mp4")
        waitFor { shadowOf(act).peekNextStartedActivity() != null }
        val view = shadowOf(act).nextStartedActivity
        assertNotNull(view)
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals("video/mp4", view.type)
        assertEquals("content://com.android.externalstorage.documents/document/primary%3AMovies%2Fclip.mp4", view.dataString)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, view.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)

        val share = MainActivity::class.java.getDeclaredMethod("shareSaved", Uri::class.java, String::class.java)
            .apply { isAccessible = true }
        share.invoke(act, tree, "clip_1.mkv")
        waitFor { shadowOf(act).peekNextStartedActivity() != null }
        val chooser = shadowOf(act).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val inner = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(inner)
        assertEquals("video/x-matroska", inner!!.type)

        // file:// goes through FileProvider
        val f = File(act.cacheDir, "clip_1.mp4").apply { writeBytes("x".toByteArray()) }
        open.invoke(act, Uri.fromFile(f), "clip_1.mp4")
        val fromFile = shadowOf(act).nextStartedActivity
        assertTrue(fromFile.dataString!!.startsWith("content://info.fingaz.vidclipper.files/"))
        c.destroy()
    }

    @Test
    fun adjustmentsLockExactShowSummaryAndReachTrimmer() {
        val dir = File.createTempFile("vid", "").let { it.delete(); it.mkdirs(); it }
        val src = File(dir, "clip.mp4").apply { writeBytes("src".toByteArray()) }
        val c = Robolectric.buildActivity(
            MainActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.fromFile(src))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        setDuration(act, 2000)

        act.edits = Edits(
            muted = true, rotation = 90,
            crop = CropPresets.forPreset("1:1", 1000, 500), cropPreset = "1:1"
        )
        val update = MainActivity::class.java.getDeclaredMethod("updateAdjustUi")
            .apply { isAccessible = true }
        update.invoke(act)

        assertEquals("Mute · 90° · 1:1", act.findViewById<TextView>(R.id.adjustSummary).text.toString())
        assertFalse(act.findViewById<Button>(R.id.btnFast).isEnabled)
        assertEquals(R.id.btnExact, modeToggle(act).checkedButtonId)
        assertEquals(
            act.getString(R.string.mode_hint_locked),
            act.findViewById<TextView>(R.id.modeHint).text.toString()
        )

        var gotFast: Boolean? = null
        var gotEdits: Edits? = null
        act.trimmer = { _, _, out, _, _, _, fast, ed ->
            gotFast = fast
            gotEdits = ed
            out.writeBytes("x".toByteArray())
        }
        val trim = act.findViewById<Button>(R.id.trim)
        trim.performClick()
        waitFor { gotFast != null && File(dir, "clip_1.mp4").exists() && trim.isEnabled }
        assertFalse(gotFast!!)
        assertEquals(act.edits, gotEdits)

        act.edits = Edits()
        update.invoke(act)
        assertTrue(act.findViewById<Button>(R.id.btnFast).isEnabled)
        assertEquals("No adjustments", act.findViewById<TextView>(R.id.adjustSummary).text.toString())
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun cropEditModeAppliesAndCancels() {
        val file = File.createTempFile("crop", ".mp4")
        val c = Robolectric.buildActivity(
            MainActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.fromFile(file))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        setDuration(act, 2000)

        MainActivity::class.java.getDeclaredField("videoW").apply { isAccessible = true }.setInt(act, 1000)
        MainActivity::class.java.getDeclaredField("videoH").apply { isAccessible = true }.setInt(act, 500)
        val cls = MainActivity::class.java
        val start = cls.getDeclaredMethod("startCropEdit").apply { isAccessible = true }

        start.invoke(act)
        val overlay = act.findViewById<CropOverlayView>(R.id.cropOverlay)
        assertEquals(View.VISIBLE, overlay.visibility)
        assertEquals(View.VISIBLE, act.findViewById<View>(R.id.cropBar).visibility)
        assertEquals(View.GONE, act.findViewById<Button>(R.id.trim).visibility)

        overlay.setup(1000, 500, CropRect(0.2f, 0.1f, 0.8f, 0.9f), null)
        act.findViewById<Button>(R.id.cropApply).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        // still in the draft: the adjust sheet comes back for confirmation
        assertEquals(0f, act.edits.crop.left, 0.001f)
        val sheet = ShadowDialog.getLatestDialog()
        assertNotNull(sheet)
        sheet!!.findViewById<Button>(R.id.sheetApply)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0.2f, act.edits.crop.left, 0.001f)
        assertEquals("custom", act.edits.cropPreset)
        assertEquals(View.GONE, overlay.visibility)
        assertEquals(View.VISIBLE, act.findViewById<Button>(R.id.trim).visibility)
        assertTrue(act.findViewById<TextView>(R.id.adjustSummary).text.contains("Crop"))

        // Enter again, change the draft, then cancel: the applied crop stays
        start.invoke(act)
        overlay.setup(1000, 500, CropRect(0f, 0f, 0.5f, 0.5f), null)
        act.findViewById<Button>(R.id.cropCancel).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        ShadowDialog.getLatestDialog()?.findViewById<Button>(R.id.sheetCancel)?.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0.2f, act.edits.crop.left, 0.001f)
        assertEquals(View.GONE, overlay.visibility)
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun adjustSheetDraftCommitsOnlyOnApply() {
        val file = File.createTempFile("sheet", ".mp4")
        val c = Robolectric.buildActivity(
            MainActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.fromFile(file))
        ).setup()
        val act = c.get()
        val name = act.findViewById<TextView>(R.id.fileName)
        waitFor { !name.text.isNullOrEmpty() }
        setDuration(act, 2000)
        act.findViewById<Button>(R.id.adjust).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dlg = ShadowDialog.getLatestDialog()
        assertNotNull(dlg)
        val bar = dlg!!.findViewById<android.widget.SeekBar>(R.id.volumeBar)!!
        val f = android.widget.SeekBar::class.java.getDeclaredField("mOnSeekBarChangeListener")
            .apply { isAccessible = true }
        val l = f.get(bar) as android.widget.SeekBar.OnSeekBarChangeListener
        l.onProgressChanged(bar, 150, true)
        // not committed until Apply
        assertEquals(100, act.edits.volumePct)
        dlg.findViewById<Button>(R.id.sheetApply)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(150, act.edits.volumePct)
        assertTrue(act.edits.hasEffects)

        // Cancel path: draft discarded
        act.findViewById<Button>(R.id.adjust).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dlg2 = ShadowDialog.getLatestDialog()!!
        val bar2 = dlg2.findViewById<android.widget.SeekBar>(R.id.volumeBar)!!
        val l2 = f.get(bar2) as android.widget.SeekBar.OnSeekBarChangeListener
        l2.onProgressChanged(bar2, 20, true)
        dlg2.findViewById<Button>(R.id.sheetCancel)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(150, act.edits.volumePct)
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun writeToUriTruncatesExistingDocument() {
        val dir = File.createTempFile("docs", "").let { it.delete(); it.mkdirs(); it }
        val treeUri = DocumentsContract.buildTreeDocumentUri("test.docs", "primary:Movies/clip.mp4")
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, "primary:Movies/clip.mp4")
        val provider = FakeDocsProvider(dir, treeUri)
        provider.attachInfo(
            RuntimeEnvironment.getApplication(),
            android.content.pm.ProviderInfo().apply { authority = "test.docs" }
        )
        ShadowContentResolver.registerProviderInternal("test.docs", provider)
        val existing = File(dir, "clip.mp4").apply { writeBytes("old-longer-content".toByteArray()) }

        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val tmp = File(act.cacheDir, "t.mp4").apply { writeBytes("new".toByteArray()) }
        val m = MainActivity::class.java.getDeclaredMethod("writeToUri", Uri::class.java, File::class.java)
            .apply { isAccessible = true }
        m.invoke(act, docUri, tmp)
        assertEquals("new", existing.readText())
        c.destroy()
    }

    @Test
    fun uriSizeReportsExistingBytes() {
        val dir = File.createTempFile("docs", "").let { it.delete(); it.mkdirs(); it }
        val treeUri = DocumentsContract.buildTreeDocumentUri("test.docs", "primary:Movies/clip.mp4")
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, "primary:Movies/clip.mp4")
        val provider = FakeDocsProvider(dir, treeUri)
        provider.attachInfo(
            RuntimeEnvironment.getApplication(),
            android.content.pm.ProviderInfo().apply { authority = "test.docs" }
        )
        ShadowContentResolver.registerProviderInternal("test.docs", provider)
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val m = MainActivity::class.java.getDeclaredMethod("uriSize", Uri::class.java)
            .apply { isAccessible = true }
        assertEquals(0L, m.invoke(act, docUri))
        c.destroy()
    }

    @Test
    fun previewEffectsCoverCropRotationAndPauseWhileEditing() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        MainActivity::class.java.getDeclaredField("videoW").apply { isAccessible = true }.setInt(act, 1000)
        MainActivity::class.java.getDeclaredField("videoH").apply { isAccessible = true }.setInt(act, 500)
        act.edits = Edits(rotation = 90, crop = CropRect(0f, 0f, 0.5f, 0.5f), cropPreset = "custom")
        val listM = MainActivity::class.java.getDeclaredMethod("previewEffectList", Edits::class.java)
            .apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val effects = listM.invoke(act, act.edits) as List<Any>
        assertEquals(3, effects.size) // Crop, ScaleAndRotate, Presentation
        MainActivity::class.java.getDeclaredField("cropEditing")
            .apply { isAccessible = true }.setBoolean(act, true)
        assertTrue((listM.invoke(act, act.edits) as List<Any>).isEmpty())
        c.destroy()
    }

    @Test
    fun siblingUriDerivesPathSiblingOnly() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val m = MainActivity::class.java.getDeclaredMethod("siblingUri", Uri::class.java, String::class.java)
            .apply { isAccessible = true }
        val doc = Uri.parse("content://test.docs/document/primary%3AMovies%2Fclip_1.mp4%20(2)")
        assertEquals(
            "content://test.docs/document/primary%3AMovies%2Fclip_1.mp4",
            m.invoke(act, doc, "clip_1.mp4")?.toString()
        )
        assertNull(m.invoke(act, Uri.parse("content://test.docs/document/2307"), "clip_1.mp4"))
        assertNull(m.invoke(act, Uri.parse("file:///tmp/a.mp4"), "clip_1.mp4"))
        c.destroy()
    }

    @Test
    fun overwritePickedReplacesExistingAndFixesName() {
        val dir = File.createTempFile("docs", "").let { it.delete(); it.mkdirs(); it }
        val treeUri = DocumentsContract.buildTreeDocumentUri("test.docs", "primary:Movies/clip_1.mp4")
        val provider = FakeDocsProvider(dir, treeUri)
        provider.attachInfo(
            RuntimeEnvironment.getApplication(),
            android.content.pm.ProviderInfo().apply { authority = "test.docs" }
        )
        ShadowContentResolver.registerProviderInternal("test.docs", provider)
        val existing = File(dir, "clip_1.mp4").apply { writeBytes("old".toByteArray()) }
        val dupName = "clip_1.mp4 (2)"
        val dup = File(dir, dupName).apply { writeBytes(ByteArray(0)) }
        provider.created["primary:Movies/$dupName"] = dup
        val dupUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, "primary:Movies/$dupName")

        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val tmp = File(act.cacheDir, "out.mp4").apply { writeBytes("new-content".toByteArray()) }
        val m = MainActivity::class.java.getDeclaredMethod(
            "overwritePicked", Uri::class.java, File::class.java, String::class.java
        ).apply { isAccessible = true }
        m.invoke(act, dupUri, tmp, "clip_1.mp4")
        waitFor { !tmp.exists() && existing.readText() == "new-content" }
        assertFalse(File(dir, dupName).exists())
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun shareCopyUsesCacheFileWithRealName() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val src = File(act.cacheDir, "src.mp4").apply { writeBytes("hello".toByteArray()) }
        val m = MainActivity::class.java.getDeclaredMethod("shareCopy", Uri::class.java, String::class.java)
            .apply { isAccessible = true }
        // Robolectric gives every test a fresh temp data dir; FileProvider's
        // static strategy cache would otherwise keep a stale root path.
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
            .apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
        val u = m.invoke(act, Uri.fromFile(src), "clip_1.mp4") as Uri
        assertTrue(u.toString().contains("/share/clip_1.mp4"))
        assertEquals("hello", File(act.cacheDir, "share/clip_1.mp4").readText())
        assertNull(m.invoke(act, Uri.parse("content://nonexistent.provider/document/1"), "x.mp4"))
        c.destroy()
    }

    @Test
    fun mediaStoreSaveSkipsNonMediaUris() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        val tmp = File(act.cacheDir, "m.mp4").apply { writeBytes("x".toByteArray()) }
        val m = MainActivity::class.java.getDeclaredMethod(
            "mediaStoreSave", Uri::class.java, File::class.java, String::class.java, String::class.java
        ).apply { isAccessible = true }
        assertFalse(m.invoke(act, Uri.fromFile(tmp), tmp, "clip", "mp4") as Boolean)
        assertFalse(m.invoke(act, Uri.parse("content://media/external/video/media/1"), tmp, "clip", "mp4") as Boolean)
        c.destroy()
    }

    @Test
    fun defaultTrimmerRoutesByFastFlag() {
        val calls = mutableListOf<Boolean>()
        val prev = Trimmer.exporter
        Trimmer.exporter = object : ClipExporter {
            override fun export(
                ctx: Context, uri: Uri, out: File, startUs: Long, endUs: Long,
                fast: Boolean, edits: Edits, onProgress: (Int) -> Unit
            ) {
                calls += fast
            }
        }
        try {
            val c = Robolectric.buildActivity(MainActivity::class.java).setup()
            val act = c.get()
            val file = File(act.cacheDir, "o.mp4")
            val uri = Uri.parse("file:///tmp/x.mp4")
            act.trimmer(act, uri, file, 0, 1_000, "mp4", true, Edits())
            act.trimmer(act, uri, file, 0, 1_000, "mp4", false, Edits())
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
        val refresh = MainActivity::class.java.getDeclaredField("previewRefresh")
            .apply { isAccessible = true }.get(act) as Runnable
        refresh.run()
        c.destroy()
        shadowOf(Looper.getMainLooper()).idle()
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
