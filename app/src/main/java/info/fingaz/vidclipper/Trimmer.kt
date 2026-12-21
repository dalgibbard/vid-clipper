package info.fingaz.vidclipper

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer

/**
 * Dependency-free trimming on top of the platform media APIs.
 *
 * fastCut:  stream copy between two timestamps (cut lands on keyframes).
 * reencode: decode + re-encode H.264/AAC for frame-accurate cuts.
 */
object Trimmer {

    private fun muxType(ext: String): Int = when {
        ext == "webm" -> MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
        else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
    }

    fun fastCut(ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, ext: String) {
        val ex = MediaExtractor()
        ctx.contentResolver.openFileDescriptor(inUri, "r")?.use { pfd ->
        ex.setDataSource(pfd.fileDescriptor)
        val mux = MediaMuxer(outFile.path, muxType(ext))
        val tracks = mutableListOf<Int>()
        for (t in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(t).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                tracks += t
                mux.addTrack(ex.getTrackFormat(t))
            }
        }
        if (tracks.isEmpty()) {
            mux.release()
            ex.release()
            error("no audio/video tracks")
        }
        mux.start()
        try {
            for (t in tracks) {
                val fmt = ex.getTrackFormat(t)
                val buf = ByteBuffer.allocate(
                    fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 20).coerceAtLeast(1 shl 16)
                )
                val info = MediaCodec.BufferInfo()
                ex.selectTrack(t)
                ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                while (true) {
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    val pts = info.presentationTimeUs
                    if (pts < startUs) {
                        ex.advance()
                        continue
                    }
                    if (pts >= endUs) break
                    info.set(0, size, pts - startUs, ex.sampleFlags)
                    buf.position(0)
                    buf.limit(size)
                    mux.writeSampleData(t, buf, info)
                    ex.advance()
                }
            }
        } finally {
            runCatching { mux.stop() }
            mux.release()
            ex.release()
        }
        } ?: error("cannot open $inUri")
    }

    fun reencode(ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, ext: String) {
        val ex = MediaExtractor()
        ctx.contentResolver.openFileDescriptor(inUri, "r")?.use { pfd ->
        ex.setDataSource(pfd.fileDescriptor)
        val mux = MediaMuxer(outFile.path, muxType(ext))
        mux.start()
        try {
            var vT = -1
            var aT = -1
            for (t in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(t).getString(MediaFormat.KEY_MIME) ?: continue
                if (vT < 0 && mime.startsWith("video/")) vT = t
                if (aT < 0 && mime.startsWith("audio/")) aT = t
            }
            if (vT < 0) error("no video track")
            encodeTrack(ex, mux, vT, startUs, endUs, "video/avc", false)
            if (aT >= 0) encodeTrack(ex, mux, aT, startUs, endUs, "audio/mp4a-latm", true)
        } finally {
            runCatching { mux.stop() }
            mux.release()
            ex.release()
        }
        } ?: error("cannot open $inUri")
    }

    private fun encodeTrack(
        ex: MediaExtractor,
        mux: MediaMuxer,
        track: Int,
        startUs: Long,
        endUs: Long,
        encMime: String,
        audio: Boolean
    ) {
        val inFmt = ex.getTrackFormat(track)
        val dec = MediaCodec.createDecoderByType(inFmt.getString(MediaFormat.KEY_MIME)!!)
        dec.configure(inFmt, null, null, 0)
        dec.start()

        // Grab codec-specific data (AVC sps/pps, AAC ASC) from the decoder first.
        val csd = mutableListOf<ByteArray>()
        val cfgInfo = MediaCodec.BufferInfo()
        while (csd.size < (if (audio) 1 else 2)) {
            val r = dec.dequeueOutputBuffer(cfgInfo, 10_000)
            if (r < 0) break
            if (cfgInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                val b = dec.getOutputBuffer(r)!!
                val arr = ByteArray(cfgInfo.size)
                b.position(cfgInfo.offset)
                b.get(arr)
                csd += arr
            }
            dec.releaseOutputBuffer(r, false)
        }

        val outFmt = MediaFormat()
        outFmt.setString(MediaFormat.KEY_MIME, encMime)
        if (audio) {
            outFmt.setInteger(MediaFormat.KEY_SAMPLE_RATE, inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE, 48_000))
            outFmt.setInteger(MediaFormat.KEY_CHANNEL_COUNT, inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 2))
            outFmt.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        } else {
            outFmt.setInteger(MediaFormat.KEY_WIDTH, inFmt.getInteger(MediaFormat.KEY_WIDTH, 1280))
            outFmt.setInteger(MediaFormat.KEY_HEIGHT, inFmt.getInteger(MediaFormat.KEY_HEIGHT, 720))
            outFmt.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            outFmt.setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
        }
        csd.forEachIndexed { i, arr -> outFmt.setByteBuffer("csd-$i", ByteBuffer.wrap(arr)) }

        val enc = MediaCodec.createEncoderByType(encMime)
        enc.configure(outFmt, null, null, 0)
        enc.start()

        val outTrack = mux.addTrack(outFmt)
        val info = MediaCodec.BufferInfo()
        var eos = false
        var signaled = false
        var done = false

        while (!done) {
            if (!eos) {
                val di = dec.dequeueInputBuffer(10_000)
                if (di >= 0) {
                    val db = dec.getInputBuffer(di)!!
                    val size = ex.readSampleData(db, 0)
                    if (size < 0) {
                        dec.queueInputBuffer(di, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eos = true
                    } else {
                        dec.queueInputBuffer(di, 0, size, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            while (true) {
                val r = dec.dequeueOutputBuffer(info, 0)
                if (r < 0) break
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    dec.releaseOutputBuffer(r, false)
                    break
                }
                val pts = info.presentationTimeUs
                if (pts in startUs until endUs) {
                    val ei = enc.dequeueInputBuffer(10_000)
                    if (ei >= 0) {
                        val eb = enc.getInputBuffer(ei)!!
                        val src = dec.getOutputBuffer(r)!!
                        src.position(info.offset)
                        src.limit(info.offset + info.size)
                        eb.position(0)
                        eb.put(src)
                        enc.queueInputBuffer(ei, 0, info.size, pts - startUs, 0)
                    }
                } else if (pts >= endUs && !signaled) {
                    signaled = true
                    enc.signalEndOfInputStream()
                }
                dec.releaseOutputBuffer(r, false)
            }
            while (true) {
                val r = enc.dequeueOutputBuffer(info, 10_000)
                if (r < 0) break
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    enc.releaseOutputBuffer(r, false)
                    done = true
                    break
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val ob = enc.getOutputBuffer(r)!!
                    ob.position(info.offset)
                    ob.limit(info.offset + info.size)
                    mux.writeSampleData(outTrack, ob, info)
                }
                enc.releaseOutputBuffer(r, false)
            }
        }
        dec.stop()
        dec.release()
        enc.stop()
        enc.release()
    }
}
