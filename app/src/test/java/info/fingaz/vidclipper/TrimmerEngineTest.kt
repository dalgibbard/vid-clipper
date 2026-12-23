package info.fingaz.vidclipper

import android.content.Context
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrimmerEngineTest {

    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val inUri: Uri = Uri.parse("content://test/input.mp4")

    private fun engineWith(vararg tracks: FakeSource.Track): Pair<FakeFactory, TrimEngine> {
        val f = FakeFactory()
        f.uriTracks[inUri.toString()] = tracks.toList()
        return f to TrimEngine(f)
    }

    private fun expectError(expected: String, block: () -> Unit) {
        try {
            block()
            fail("expected error: $expected")
        } catch (e: IllegalStateException) {
            assertEquals(expected, e.message)
        }
    }

    // ---------- fastCut ----------

    @Test
    fun fastCutStartsAtKeyframeAtOrBeforeRequestedStartAndShiftsPts() {
        val (f, engine) = engineWith(
            videoTrack(0, 1000, 2000, 3000),
            audioTrack(0, 500, 1000, 1500, 2000, 2500, 3000)
        )
        val out = File.createTempFile("out", ".mp4")

        engine.fastCut(ctx, inUri, out, 1_500_000, 2_500_000, "mp4")

        val mux = f.muxers[out.path]!!
        assertEquals(2, mux.formats.size)
        assertFalse("addTrack must precede start()", mux.addTrackAfterStart)
        assertTrue(mux.started)
        assertTrue(mux.stopped)
        assertTrue(mux.closed)
        // video starts at the 1s keyframe (before the requested 1.5s start)
        assertEquals(listOf(0L, 1_000_000L), mux.ptsFor(0))
        // audio is cut at the same keyframe so A/V stay aligned, stops before 2.5s
        assertEquals(listOf(0L, 500_000L, 1_000_000L), mux.ptsFor(1))
        assertTrue(f.openedSources.isNotEmpty() && f.openedSources.all { it.closed })
    }

    @Test
    fun fastCutSkipsNonAvTracksAndKeepsMuxTrackIndices() {
        val f = FakeFactory()
        val video = FakeSource.Track(
            videoFormat(64),
            listOf(FakeSample(0), FakeSample(1_000_000), FakeSample(2_000_000))
        )
        val text = FakeSource.Track(textFormat(), listOf(FakeSample(0)))
        val audio = audioTrack(0, 1000, 2000)
        f.uriTracks[inUri.toString()] = listOf(video, text, audio)
        val engine = TrimEngine(f)
        val out = File.createTempFile("out", ".mp3")

        engine.fastCut(ctx, inUri, out, 0, 2_000_000, "mkv")

        val mux = f.muxers[out.path]!!
        assertEquals(2, mux.formats.size)
        // audio samples are written to mux track 1, not to extractor index 2
        assertEquals(setOf(0, 1), mux.written.map { it.track }.toSet())
        assertEquals(listOf(0L, 1_000_000L), mux.ptsFor(0))
        assertEquals(listOf(0L, 1_000_000L), mux.ptsFor(1))
    }

    @Test
    fun fastCutAudioOnlyUsesRequestedStart() {
        val (f, engine) = engineWith(audioTrack(0, 500, 1000, 1500, 2000, 2500, 3000))
        val out = File.createTempFile("out", ".m4a")

        engine.fastCut(ctx, inUri, out, 1_000_000, 2_500_000, "mp4")

        val mux = f.muxers[out.path]!!
        assertEquals(1, mux.formats.size)
        assertEquals(listOf(0L, 500_000L, 1_000_000L), mux.ptsFor(0))
    }

    @Test
    fun fastCutFailsWithoutAvTracksAndClosesResources() {
        val f = FakeFactory()
        f.uriTracks[inUri.toString()] = listOf(FakeSource.Track(textFormat(), listOf(FakeSample(0))))
        val engine = TrimEngine(f)
        val out = File.createTempFile("out", ".mp4")

        expectError("no audio/video tracks") { engine.fastCut(ctx, inUri, out, 0, 1000, "mp4") }
        assertTrue(f.openedSources.single().closed)
        assertTrue(f.muxers[out.path]!!.closed)
    }

    // ---------- reencode ----------

    @Test
    fun reencodeCutsVideoAndAudioToRangeAndRemuxes() {
        val (f, engine) = engineWith(
            videoTrack(0, 1000, 2000, 3000, 4000),
            audioTrack(0, 1000, 2000, 3000, 4000)
        )
        val dir = File.createTempFile("dir", "").parentFile!!
        val out = File(dir, "reencode_${System.nanoTime()}.mp4")

        engine.reencode(ctx, inUri, out, 1_000_000, 3_000_000, "mp4")

        val mux = f.muxers[out.path]!!
        assertEquals(2, mux.formats.size)
        assertFalse("addTrack must precede start()", mux.addTrackAfterStart)
        assertTrue(mux.started)
        assertTrue(mux.stopped)
        // frames 1s and 2s of a [1s, 3s) range, shifted to start at 0
        assertEquals(listOf(0L, 1_000_000L), mux.ptsFor(0))
        assertEquals(listOf(0L, 1_000_000L), mux.ptsFor(1))
        // each encoder got EOS exactly once (queued input buffer, not signalEndOfInputStream)
        assertEquals(2, f.encoders.size)
        assertTrue(f.encoders.all { it.eosInputQueued == 1 })
        assertTrue(f.encoders.all { it.started && it.stopped && it.closed })
        // temp tracks are cleaned up
        assertFalse(File(dir, "vid_track.mp4").exists())
        assertFalse(File(dir, "aud_track.mp4").exists())
    }

    @Test
    fun reencodeCompletesWhenDecoderReachesEofBeforeRangeEnd() {
        val (f, engine) = engineWith(
            videoTrack(0, 1000, 2000, 3000, 4000),
            audioTrack(0, 1000, 2000, 3000, 4000)
        )
        val out = File.createTempFile("out", ".mp4")

        // range end (10s) is past the end of the file: used to spin forever
        engine.reencode(ctx, inUri, out, 0, 10_000_000, "mp4")

        val mux = f.muxers[out.path]!!
        assertEquals(listOf(0L, 1_000_000L, 2_000_000L, 3_000_000L, 4_000_000L), mux.ptsFor(0))
        assertEquals(listOf(0L, 1_000_000L, 2_000_000L, 3_000_000L, 4_000_000L), mux.ptsFor(1))
    }

    @Test
    fun reencodeToleratesAudioEncoderFailure() {
        val (f, engine) = engineWith(
            videoTrack(0, 1000, 2000, 3000),
            audioTrack(0, 1000, 2000, 3000)
        )
        f.failAudioEncoder = true
        val out = File.createTempFile("out", ".mp4")

        engine.reencode(ctx, inUri, out, 0, 2_000_000, "mp4")

        val mux = f.muxers[out.path]!!
        assertEquals(1, mux.formats.size)
        assertEquals(listOf(0L, 1_000_000L), mux.ptsFor(0))
    }

    @Test
    fun reencodeVideoOnlySourceProducesSingleTrack() {
        val (f, engine) = engineWith(videoTrack(0, 1000, 2000, 3000))
        val out = File.createTempFile("out", ".mov")

        engine.reencode(ctx, inUri, out, 0, 3_000_000, "mov")

        val mux = f.muxers[out.path]!!
        assertEquals(1, mux.formats.size)
        assertEquals(listOf(0L, 1_000_000L, 2_000_000L), mux.ptsFor(0))
    }

    @Test
    fun reencodeFailsWithoutVideoTrack() {
        val (_, engine) = engineWith(audioTrack(0, 1000, 2000))
        val out = File.createTempFile("out", ".mp4")

        expectError("no video track") { engine.reencode(ctx, inUri, out, 0, 1_000_000, "mp4") }
    }
}
