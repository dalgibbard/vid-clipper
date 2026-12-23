package info.fingaz.vidclipper

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer

/**
 * Thin wrappers over the platform media classes so the trim logic itself can be
 * exercised by unit tests with fakes (the real codecs/muxer need a device).
 */
internal interface SampleSource : Closeable {
    fun trackCount(): Int
    fun format(index: Int): MediaFormat
    fun selectTrack(index: Int)
    fun unselectTrack(index: Int)
    fun seekTo(timeUs: Long, mode: Int)
    fun readSampleData(buf: ByteBuffer, offset: Int): Int
    val sampleTime: Long
    val sampleFlags: Int
    fun advance()
}

internal interface MuxSink : Closeable {
    fun addTrack(format: MediaFormat): Int
    fun start()
    fun writeSampleData(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo)
    fun stop()
}

internal interface CodecHandle : Closeable {
    fun configure(format: MediaFormat, encode: Boolean)
    fun configureWithSurface(format: MediaFormat, surface: android.view.Surface, encode: Boolean) =
        configure(format, encode)
    fun createInputSurface(): android.view.Surface? = null
    fun releaseOutputRender(index: Int, render: Boolean) = releaseOutput(index)
    fun start()
    fun dequeueInputBuffer(timeoutUs: Long): Int
    fun inputBuffer(index: Int): ByteBuffer?
    fun queueInput(index: Int, offset: Int, size: Int, ptsUs: Long, flags: Int)
    fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int
    fun outputBuffer(index: Int): ByteBuffer?
    fun releaseOutput(index: Int)
    fun signalEndOfInputStream()
    fun outputFormat(): MediaFormat
    fun stop()
}

internal interface MediaFactory {
    /** Real codecs use the surface pipeline for video; fakes keep the buffer path. */
    val supportsSurface: Boolean get() = true
    fun source(ctx: Context, uri: Uri): SampleSource
    fun source(file: File): SampleSource
    fun muxer(file: File, ext: String): MuxSink
    fun decoder(mime: String): CodecHandle
    fun encoder(mime: String): CodecHandle
}

/**
 * Dependency-free trimming on top of the platform media APIs.
 *
 * fastCut:  stream copy between two timestamps; the cut starts on the video
 *           keyframe at or before the requested start so A/V stay aligned.
 * reencode: decode + re-encode H.264/AAC for frame-accurate cuts. Video and
 *           audio are encoded to separate temp files and then remuxed, because
 *           a MediaMuxer only accepts addTrack() before start() and the encoder
 *           output format (with SPS/PPS) is only known after the first frames.
 */
object Trimmer {

    /** Optional progress callback (0..100) for long transcodes. */
    @Volatile
    var onProgress: ((Int) -> Unit)? = null

    fun muxType(ext: String): Int = when (ext) {
        "webm" -> MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
        else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
    }

    fun fastCut(ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, ext: String) =
        TrimEngine(RealMediaFactory()).fastCut(ctx, inUri, outFile, startUs, endUs, ext)

    fun reencode(ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, ext: String) =
        TrimEngine(RealMediaFactory()).reencode(ctx, inUri, outFile, startUs, endUs, ext)
}

internal class TrimEngine(private val f: MediaFactory) {

    private fun bufferFor(src: SampleSource, t: Int): ByteBuffer {
        val fmt = src.format(t)
        val cap = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
        return ByteBuffer.allocate(if (cap > 0) cap else 1 shl 22)
    }

    fun fastCut(ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, ext: String) {
        f.source(ctx, inUri).use { src ->
            val mux = f.muxer(outFile, ext)
            var started = false
            try {
                val tracks = mutableListOf<Pair<Int, Int>>() // extractor track -> muxer track
                var vIndex = -1
                for (t in 0 until src.trackCount()) {
                    val mime = src.format(t).getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/")) {
                        if (vIndex < 0) vIndex = t
                        tracks += t to mux.addTrack(src.format(t))
                    } else if (mime.startsWith("audio/")) {
                        tracks += t to mux.addTrack(src.format(t))
                    }
                }
                if (tracks.isEmpty()) error("no audio/video tracks")

                // A stream copy can only start on a sync sample: find the video
                // keyframe at or before startUs and cut both tracks there.
                var actualStart = startUs
                if (vIndex >= 0) {
                    src.selectTrack(vIndex)
                    src.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    if (src.readSampleData(bufferFor(src, vIndex), 0) >= 0 && src.sampleTime >= 0) {
                        actualStart = src.sampleTime
                    }
                    src.unselectTrack(vIndex)
                }

                mux.start()
                started = true
                for ((t, muxTrack) in tracks) {
                    val buf = bufferFor(src, t)
                    val info = MediaCodec.BufferInfo()
                    src.selectTrack(t)
                    src.seekTo(actualStart, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    while (true) {
                        val size = src.readSampleData(buf, 0)
                        if (size < 0) break
                        val pts = src.sampleTime
                        if (pts >= endUs) break
                        if (pts >= actualStart) {
                            info.set(0, size, pts - actualStart, src.sampleFlags)
                            buf.position(0)
                            buf.limit(size)
                            mux.writeSampleData(muxTrack, buf, info)
                        }
                        src.advance()
                    }
                    src.unselectTrack(t)
                }
            } finally {
                if (started) runCatching { mux.stop() }
                mux.close()
            }
        }
    }

    fun reencode(ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, ext: String) {
        var vT = -1
        var aT = -1
        f.source(ctx, inUri).use { src ->
            for (t in 0 until src.trackCount()) {
                val mime = src.format(t).getString(MediaFormat.KEY_MIME) ?: continue
                if (vT < 0 && mime.startsWith("video/")) vT = t
                if (aT < 0 && mime.startsWith("audio/")) aT = t
            }
        }
        if (vT < 0) error("no video track")

        val dir = outFile.parentFile ?: error("no parent dir")
        val vTmp = File(dir, "vid_track.mp4")
        val aTmp = File(dir, "aud_track.mp4")
        vTmp.delete()
        aTmp.delete()
        try {
            if (f.supportsSurface) {
                encodeVideoSurface(ctx, inUri, vT, startUs, endUs, vTmp)
            } else {
                encodeTrack(ctx, inUri, vT, startUs, endUs, vTmp, false)
            }
            if (!vTmp.exists() || vTmp.length() == 0L) error("no video produced")
            var haveAudio = false
            if (aT >= 0) {
                haveAudio = runCatching {
                    encodeTrack(ctx, inUri, aT, startUs, endUs, aTmp, true)
                    aTmp.length() > 0
                }.getOrDefault(false)
            }
            remux(vTmp, if (haveAudio) aTmp else null, outFile, ext)
        } finally {
            vTmp.delete()
            aTmp.delete()
        }
    }

    /**
     * Surface pipeline for video: the decoder renders frames straight into the
     * encoder's input surface, so the encoder handles colour conversion and
     * scaling itself (no raw-buffer copy, no format mismatch).
     */
    private fun encodeVideoSurface(
        ctx: Context,
        inUri: Uri,
        track: Int,
        startUs: Long,
        endUs: Long,
        outFile: File
    ) {
        val src = f.source(ctx, inUri)
        val inFmt = src.format(track)
        src.selectTrack(track)
        src.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        val encFmt = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC,
            inFmt.getInteger(MediaFormat.KEY_WIDTH, 1280),
            inFmt.getInteger(MediaFormat.KEY_HEIGHT, 720)
        ).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, inFmt.getInteger(MediaFormat.KEY_BIT_RATE, 4_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, inFmt.getInteger(MediaFormat.KEY_FRAME_RATE, 30))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val enc = f.encoder(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(encFmt, encode = true)
        val surface = enc.createInputSurface() ?: error("encoder has no input surface")
        enc.start()

        val dec = f.decoder(inFmt.getString(MediaFormat.KEY_MIME)!!)
        dec.configureWithSurface(inFmt, surface, encode = false)
        dec.start()

        val mux = f.muxer(outFile, "mp4")
        var muxStarted = false
        var outTrack = -1
        var decEos = false
        var encEos = false
        var done = false
        val info = MediaCodec.BufferInfo()
        val t0 = System.nanoTime()
        var iter = 0
        var lastPct = -1
        val span = (endUs - startUs).coerceAtLeast(1)

        try {
            while (!done) {
                iter++
                if (System.nanoTime() - t0 > 30_000_000_000L) {
                    throw IllegalStateException(
                        "video encode stalled: decEos=$decEos encEos=$encEos outTrack=$outTrack " +
                            "muxStarted=$muxStarted iter=$iter"
                    )
                }
                if (!decEos && !encEos) {
                    val di = dec.dequeueInputBuffer(10_000)
                    if (di >= 0) {
                        val db = dec.inputBuffer(di)!!
                        val size = src.readSampleData(db, 0)
                        if (size < 0) {
                            dec.queueInput(di, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            decEos = true
                        } else {
                            val st = src.sampleTime
                            dec.queueInput(di, 0, size, st, 0)
                            val pct = (((st - startUs).toDouble() / span) * 100).toInt().coerceIn(0, 100)
                            if (pct > lastPct) {
                                lastPct = pct
                                Trimmer.onProgress?.invoke(pct)
                            }
                            src.advance()
                        }
                    }
                }
                if (!encEos) {
                    while (true) {
                        val r = dec.dequeueOutputBuffer(info, 0)
                        if (r == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                        if (r < 0) break
                        val pts = info.presentationTimeUs
                        val eosFrame = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val inRange = !eosFrame && pts >= startUs && pts < endUs
                        dec.releaseOutputRender(r, inRange)
                        if (eosFrame || pts >= endUs) {
                            enc.signalEndOfInputStream()
                            encEos = true
                            break
                        }
                    }
                }
                while (true) {
                    val r = enc.dequeueOutputBuffer(info, if (encEos) 10_000 else 0)
                    if (r == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        outTrack = mux.addTrack(enc.outputFormat())
                        mux.start()
                        muxStarted = true
                        continue
                    }
                    if (r < 0) break
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        enc.releaseOutputRender(r, false)
                        done = true
                        break
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxStarted) {
                        val ob = enc.outputBuffer(r)!!
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        mux.writeSampleData(outTrack, ob, info)
                    }
                    enc.releaseOutputRender(r, false)
                }
            }
        } finally {
            runCatching { dec.stop() }
            dec.close()
            runCatching { enc.stop() }
            enc.close()
            if (muxStarted) runCatching { mux.stop() }
            mux.close()
            runCatching { surface.release() }
            src.close()
        }
    }

    /** Decodes one source track and re-encodes the [startUs, endUs) range to a single-track MP4. */
    private fun encodeTrack(
        ctx: Context,
        inUri: Uri,
        track: Int,
        startUs: Long,
        endUs: Long,
        outFile: File,
        audio: Boolean
    ) {
        val src = f.source(ctx, inUri)
        val inFmt = src.format(track)
        src.selectTrack(track)
        src.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        val dec = f.decoder(inFmt.getString(MediaFormat.KEY_MIME)!!)
        dec.configure(inFmt, encode = false)
        dec.start()

        val encMime = if (audio) MediaFormat.MIMETYPE_AUDIO_AAC else MediaFormat.MIMETYPE_VIDEO_AVC
        // Encoder resolution must match the decoder output or the frame copy overflows.
        val w = inFmt.getInteger(MediaFormat.KEY_WIDTH, 1280)
        val h = inFmt.getInteger(MediaFormat.KEY_HEIGHT, 720)
        val encFmt = if (audio) {
            MediaFormat.createAudioFormat(
                encMime,
                inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE, 48_000),
                inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 2)
            ).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }
        } else {
            MediaFormat.createVideoFormat(
                encMime,
                w,
                h
            ).apply {
                setInteger(
                    MediaFormat.KEY_BIT_RATE,
                    inFmt.getInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
                )
                setInteger(MediaFormat.KEY_FRAME_RATE, inFmt.getInteger(MediaFormat.KEY_FRAME_RATE, 30))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    inFmt.getInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
                    )
                )
            }
        }
        var enc = f.encoder(encMime)
        runCatching { enc.configure(encFmt, encode = true); enc.start() }.getOrElse {
            runCatching { enc.close() }
            val enc2 = f.encoder(encMime)
            val minFmt = if (audio) {
                MediaFormat.createAudioFormat(encMime, 48_000, 2)
            } else {
                MediaFormat.createVideoFormat(encMime, 1280, 720)
                    .apply { setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000) }
            }
            enc2.configure(minFmt, encode = true)
            enc2.start()
            enc = enc2
        }

        val mux = f.muxer(outFile, "mp4")
        var muxStarted = false
        var outTrack = -1
        var decEos = false
        var encEos = false
        var eosQueued = false
        var done = false
        val info = MediaCodec.BufferInfo()
        val t0 = System.nanoTime()
        var iter = 0
        var lastPct = -1
        val span = (endUs - startUs).coerceAtLeast(1)

        try {
            while (!done) {
                iter++
                if (System.nanoTime() - t0 > 30_000_000_000L) {
                    throw IllegalStateException(
                        "encode stalled: decEos=$decEos encEos=$encEos eosQueued=$eosQueued " +
                            "outTrack=$outTrack muxStarted=$muxStarted iter=$iter"
                    )
                }
                // Buffer-mode encoders need an EOS-flagged input buffer, not signalEndOfInputStream().
                if (encEos && !eosQueued) {
                    val qi = enc.dequeueInputBuffer(0)
                    if (qi >= 0) {
                        enc.queueInput(qi, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eosQueued = true
                    }
                }
                // feed the decoder
                if (!decEos && !encEos) {
                    val di = dec.dequeueInputBuffer(10_000)
                    if (di >= 0) {
                        val db = dec.inputBuffer(di)!!
                        val size = src.readSampleData(db, 0)
                        if (size < 0) {
                            dec.queueInput(di, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            decEos = true
                            if (!encEos) encEos = true
                        } else {
                            val st = src.sampleTime
                            dec.queueInput(di, 0, size, st, 0)
                            val pct = (((st - startUs).toDouble() / span) * 100).toInt().coerceIn(0, 100)
                            if (pct > lastPct) {
                                lastPct = pct
                                Trimmer.onProgress?.invoke(pct)
                            }
                            src.advance()
                        }
                    }
                }
                // decoder -> encoder
                while (true) {
                    val r = dec.dequeueOutputBuffer(info, 0)
                    if (r == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                    if (r < 0) break
                    val pts = info.presentationTimeUs
                    val eosFrame = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (!eosFrame && pts >= endUs && !encEos) {
                        encEos = true
                    }
                    if (!eosFrame && !encEos && pts >= startUs && pts < endUs) {
                        val ei = enc.dequeueInputBuffer(10_000)
                        if (ei >= 0) {
                            val srcBuf = dec.outputBuffer(r)!!
                            srcBuf.position(info.offset)
                            srcBuf.limit(info.offset + info.size)
                            val eb = enc.inputBuffer(ei)!!
                            if (info.size <= eb.capacity()) {
                                eb.position(0)
                                eb.put(srcBuf)
                                enc.queueInput(ei, 0, info.size, pts - startUs, 0)
                            }
                        }
                    }
                    dec.releaseOutput(r)
                    if (eosFrame) {
                        if (!encEos) encEos = true
                        break
                    }
                }
                // encoder -> muxer
                while (true) {
                    val r = enc.dequeueOutputBuffer(info, if (eosQueued) 10_000 else 0)
                    if (r == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        outTrack = mux.addTrack(enc.outputFormat())
                        mux.start()
                        muxStarted = true
                        continue
                    }
                    if (r < 0) break
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        enc.releaseOutput(r)
                        done = true
                        break
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxStarted) {
                        val ob = enc.outputBuffer(r)!!
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        mux.writeSampleData(outTrack, ob, info)
                    }
                    enc.releaseOutput(r)
                }
            }
        } finally {
            var muxStopErr: Throwable? = null
            runCatching { dec.stop() }
            dec.close()
            runCatching { enc.stop() }
            enc.close()
            if (muxStarted) try { mux.stop() } catch (t: Throwable) { muxStopErr = t }
            mux.close()
            src.close()
            if (muxStopErr != null) {
                throw IllegalStateException("mux stop failed: ${muxStopErr.message}", muxStopErr)
            }
        }
    }

    /** Copies the encoded video track (and optional audio track) into the final container. */
    private fun remux(videoFile: File, audioFile: File?, outFile: File, ext: String) {
        val v = f.source(videoFile)
        val a = audioFile?.let { f.source(it) }
        val mux = f.muxer(outFile, ext)
        var started = false
        try {
            if (v.trackCount() < 1) {
                error("encoded video has no tracks (len=${videoFile.length()} bytes)")
            }
            if (a != null && a.trackCount() < 1) {
                error("encoded audio has no tracks (len=${audioFile.length()} bytes)")
            }
            val vOut = mux.addTrack(v.format(0))
            val aOut = if (a != null) mux.addTrack(a.format(0)) else -1
            mux.start()
            started = true
            copyTrack(v, vOut, mux)
            if (a != null && aOut >= 0) copyTrack(a, aOut, mux)
        } finally {
            if (started) runCatching { mux.stop() }
            mux.close()
            v.close()
            a?.close()
        }
    }

    private fun copyTrack(src: SampleSource, outTrack: Int, mux: MuxSink) {
        val buf = bufferFor(src, 0)
        src.selectTrack(0)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val size = src.readSampleData(buf, 0)
            if (size < 0) break
            info.set(0, size, src.sampleTime, src.sampleFlags)
            buf.position(0)
            buf.limit(size)
            mux.writeSampleData(outTrack, buf, info)
            src.advance()
        }
        src.unselectTrack(0)
    }
}

private class RealMediaFactory : MediaFactory {
    override fun source(ctx: Context, uri: Uri): SampleSource = RealSource(ctx, uri)
    override fun source(file: File): SampleSource = RealSource(file.path)
    override fun muxer(file: File, ext: String): MuxSink = RealMuxer(file, Trimmer.muxType(ext))
    override fun decoder(mime: String): CodecHandle = RealCodec(mime, encoder = false)
    override fun encoder(mime: String): CodecHandle = RealCodec(mime, encoder = true)
}

private class RealSource : SampleSource {
    private val pfd: ParcelFileDescriptor?
    private val ex = MediaExtractor()

    constructor(ctx: Context, uri: Uri) {
        pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: error("cannot open $uri")
        ex.setDataSource(pfd.fileDescriptor)
    }

    constructor(path: String) {
        pfd = null
        ex.setDataSource(path)
    }

    override fun trackCount(): Int = ex.trackCount
    override fun format(index: Int): MediaFormat = ex.getTrackFormat(index)
    override fun selectTrack(index: Int) = ex.selectTrack(index)
    override fun unselectTrack(index: Int) = ex.unselectTrack(index)
    override fun seekTo(timeUs: Long, mode: Int) = ex.seekTo(timeUs, mode)
    override fun readSampleData(buf: ByteBuffer, offset: Int): Int = ex.readSampleData(buf, offset)
    override val sampleTime: Long get() = ex.sampleTime
    override val sampleFlags: Int get() = ex.sampleFlags
    override fun advance() {
        ex.advance()
    }

    override fun close() {
        runCatching { ex.release() }
        runCatching { pfd?.close() }
    }
}

private class RealMuxer(file: File, type: Int) : MuxSink {
    private val m = MediaMuxer(file.path, type)
    override fun addTrack(format: MediaFormat): Int = m.addTrack(format)
    override fun start() = m.start()
    override fun writeSampleData(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) =
        m.writeSampleData(track, buf, info)
    override fun stop() = m.stop()
    override fun close() {
        m.release()
    }
}

private class RealCodec(mime: String, encoder: Boolean) : CodecHandle {
    private val c = if (encoder) MediaCodec.createEncoderByType(mime) else MediaCodec.createDecoderByType(mime)
    override fun configure(format: MediaFormat, encode: Boolean) =
        c.configure(format, null, null, if (encode) MediaCodec.CONFIGURE_FLAG_ENCODE else 0)
    override fun configureWithSurface(format: MediaFormat, surface: android.view.Surface, encode: Boolean) =
        c.configure(format, surface, null, if (encode) MediaCodec.CONFIGURE_FLAG_ENCODE else 0)
    override fun createInputSurface(): android.view.Surface = c.createInputSurface()
    override fun releaseOutputRender(index: Int, render: Boolean) = c.releaseOutputBuffer(index, render)
    override fun start() = c.start()
    override fun dequeueInputBuffer(timeoutUs: Long): Int = c.dequeueInputBuffer(timeoutUs)
    override fun inputBuffer(index: Int): ByteBuffer? = c.getInputBuffer(index)
    override fun queueInput(index: Int, offset: Int, size: Int, ptsUs: Long, flags: Int) =
        c.queueInputBuffer(index, offset, size, ptsUs, flags)
    override fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int =
        c.dequeueOutputBuffer(info, timeoutUs)
    override fun outputBuffer(index: Int): ByteBuffer? = c.getOutputBuffer(index)
    override fun releaseOutput(index: Int) = c.releaseOutputBuffer(index, false)
    override fun signalEndOfInputStream() = c.signalEndOfInputStream()
    override fun outputFormat(): MediaFormat = c.outputFormat
    override fun stop() = c.stop()
    override fun close() {
        runCatching { c.stop() }
        c.release()
    }
}
