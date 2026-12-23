package info.fingaz.vidclipper

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer

/** In-memory fakes for the media plumbing behind [TrimEngine]. */

class FakeSample(val ptsUs: Long, val flags: Int = MediaCodec.BUFFER_FLAG_KEY_FRAME, val data: ByteArray = byteArrayOf(1, 2, 3))

class FakeSource(val tracks: List<Track>) : SampleSource {
    class Track(val format: MediaFormat, val samples: List<FakeSample>)

    private var selected = -1
    private var pos = 0
    var closed = false

    override fun trackCount(): Int = tracks.size
    override fun format(index: Int): MediaFormat = tracks[index].format

    override fun selectTrack(index: Int) {
        check(selected == -1) { "selectTrack($index) while track $selected still selected" }
        selected = index
        pos = 0
    }

    override fun unselectTrack(index: Int) {
        check(selected == index) { "unselectTrack($index) but $selected is selected" }
        selected = -1
    }

    override fun seekTo(timeUs: Long, mode: Int) {
        check(selected >= 0) { "seekTo with no selected track" }
        check(mode == android.media.MediaExtractor.SEEK_TO_PREVIOUS_SYNC) { "unexpected seek mode $mode" }
        val samples = tracks[selected].samples
        val idx = samples.indexOfLast { it.ptsUs <= timeUs && it.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0 }
        pos = if (idx >= 0) idx else 0
    }

    override fun readSampleData(buf: ByteBuffer, offset: Int): Int {
        check(selected >= 0) { "readSampleData with no selected track" }
        val samples = tracks[selected].samples
        if (pos >= samples.size) return -1
        val d = samples[pos].data
        buf.clear()
        buf.put(d)
        return d.size
    }

    override val sampleTime: Long
        get() {
            val samples = tracks[selected].samples
            return if (pos < samples.size) samples[pos].ptsUs else -1
        }

    override val sampleFlags: Int
        get() {
            val samples = tracks[selected].samples
            return if (pos < samples.size) samples[pos].flags else 0
        }

    override fun advance() {
        pos++
    }

    override fun close() {
        closed = true
    }
}

class FakeMux(val file: File, val ext: String) : MuxSink {
    class Written(val track: Int, val ptsUs: Long, val bytes: ByteArray)

    val formats = mutableListOf<MediaFormat>()
    val written = mutableListOf<Written>()
    var started = false
    var stopped = false
    var addTrackAfterStart = false
    var closed = false

    override fun addTrack(format: MediaFormat): Int {
        if (started) addTrackAfterStart = true
        formats += format
        return formats.size - 1
    }

    override fun start() {
        started = true
    }

    override fun writeSampleData(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        check(started) { "writeSampleData before start()" }
        check(track in formats.indices) { "bad mux track $track" }
        val bytes = ByteArray(info.size)
        buf.position(info.offset)
        buf.get(bytes)
        written += Written(track, info.presentationTimeUs, bytes)
        file.appendBytes(bytes)
    }

    override fun stop() {
        stopped = true
    }

    override fun close() {
        closed = true
    }

    fun ptsFor(track: Int): List<Long> = written.filter { it.track == track }.map { it.ptsUs }

    /** Turns what was written into a source, as remux() would read it back. */
    fun asSource(): FakeSource = FakeSource(
        formats.mapIndexed { ti, fmt ->
            FakeSource.Track(fmt, written.filter { it.track == ti }.map { FakeSample(it.ptsUs, data = it.bytes) })
        }
    )
}

class FakeCodec(val mime: String, val isEncoder: Boolean) : CodecHandle {
    private class Queued(val pts: Long, val bytes: ByteArray, val flags: Int)

    private val inputQueue = ArrayDeque<Queued>()
    private val outputQueue = ArrayDeque<Queued>()
    private val inBuf: ByteBuffer = ByteBuffer.allocate(1 shl 20)
    private val outBuf: ByteBuffer = ByteBuffer.allocate(1 shl 20)
    private var inputBusy = false
    private var formatChangePending = true
    private var configPending = isEncoder
    private var eosEmitted = false
    private var calls = 0

    var configured: MediaFormat? = null
    var started = false
    var stopped = false
    var closed = false
    var eosSignals = 0
    var eosInputQueued = 0

    private fun guard() {
        if (++calls > 200_000) error("loop guard: codec spinning")
    }

    override fun configure(format: MediaFormat, encode: Boolean) {
        check(encode == isEncoder) { "encode flag mismatch on $mime" }
        configured = format
    }

    override fun start() {
        started = true
    }

    override fun dequeueInputBuffer(timeoutUs: Long): Int {
        guard()
        if (isEncoder && eosSignals > 0) return -1
        if (inputBusy) return -1
        inputBusy = true
        return 0
    }

    override fun inputBuffer(index: Int): ByteBuffer {
        inBuf.clear()
        return inBuf
    }

    override fun queueInput(index: Int, offset: Int, size: Int, ptsUs: Long, flags: Int) {
        check(inputBusy) { "queueInput without a dequeued slot" }
        inputBusy = false
        if (isEncoder && eosSignals > 0) error("queueInput after EOS on encoder")
        val bytes = ByteArray(size)
        val dup = inBuf.duplicate()
        dup.position(offset)
        dup.get(bytes)
        if (flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
            if (isEncoder) eosInputQueued++
            outputQueue += Queued(ptsUs, ByteArray(0), flags)
        } else if (isEncoder) {
            outputQueue += Queued(ptsUs, bytes, flags)
        } else {
            inputQueue += Queued(ptsUs, bytes, flags)
        }
    }

    override fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int {
        guard()
        if (formatChangePending) {
            formatChangePending = false
            return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
        }
        if (configPending) {
            configPending = false
            emit(info, Queued(0, byteArrayOf(9, 9), MediaCodec.BUFFER_FLAG_CODEC_CONFIG))
            return 0
        }
        if (!isEncoder && outputQueue.isEmpty() && inputQueue.isNotEmpty()) {
            while (inputQueue.isNotEmpty()) outputQueue += inputQueue.removeFirst()
        }
        if (isEncoder && eosSignals > 0 && outputQueue.isEmpty() && !eosEmitted) {
            eosEmitted = true
            emit(info, Queued(0, ByteArray(0), MediaCodec.BUFFER_FLAG_END_OF_STREAM))
            return 0
        }
        val q = outputQueue.removeFirstOrNull() ?: return -1
        emit(info, q)
        return 0
    }

    private fun emit(info: MediaCodec.BufferInfo, q: Queued) {
        outBuf.clear()
        outBuf.put(q.bytes)
        info.set(0, q.bytes.size, q.pts, q.flags)
    }

    override fun outputBuffer(index: Int): ByteBuffer = outBuf

    override fun releaseOutput(index: Int) {}

    override fun signalEndOfInputStream() {
        if (!isEncoder) error("signalEndOfInputStream on a decoder")
        if (eosSignals > 0) error("EOS signalled twice")
        eosSignals++
    }

    override fun outputFormat(): MediaFormat =
        MediaFormat(configured!!).apply { setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(1, 2))) }

    override fun stop() {
        stopped = true
    }

    override fun close() {
        closed = true
    }
}

internal class FakeFactory : MediaFactory {
    override val supportsSurface: Boolean get() = false
    val uriTracks = mutableMapOf<String, List<FakeSource.Track>>()
    val openedSources = mutableListOf<FakeSource>()
    val muxers = mutableMapOf<String, FakeMux>()
    val decoders = mutableListOf<FakeCodec>()
    val encoders = mutableListOf<FakeCodec>()
    var failAudioEncoder = false

    override fun source(ctx: Context, uri: Uri): SampleSource =
        FakeSource(uriTracks[uri.toString()] ?: error("no fake source for $uri")).also { openedSources += it }

    override fun source(file: File): SampleSource =
        muxers[file.path]?.asSource() ?: error("no fake file source for ${file.path}")

    override fun muxer(file: File, ext: String): MuxSink =
        FakeMux(file, ext).also { muxers[file.path] = it }

    override fun decoder(mime: String): CodecHandle =
        FakeCodec(mime, isEncoder = false).also { decoders += it }

    override fun encoder(mime: String): CodecHandle {
        if (failAudioEncoder && mime.startsWith("audio/")) error("no audio encoder on this device")
        return FakeCodec(mime, isEncoder = true).also { encoders += it }
    }
}

fun videoFormat(maxInput: Int = 0): MediaFormat =
    MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 640, 360).apply {
        if (maxInput > 0) setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInput)
    }

fun audioFormat(): MediaFormat =
    MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 2)

fun textFormat(): MediaFormat =
    MediaFormat.createSubtitleFormat("text/vtt", "en")

fun videoTrack(vararg ptsMs: Long, syncAt: Set<Int>? = null): FakeSource.Track {
    val samples = ptsMs.mapIndexed { i, ms ->
        val flags = if (syncAt == null || i in syncAt) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        FakeSample(ms * 1000, flags)
    }
    return FakeSource.Track(videoFormat(), samples)
}

fun audioTrack(vararg ptsMs: Long): FakeSource.Track =
    FakeSource.Track(audioFormat(), ptsMs.map { FakeSample(it * 1000) })
