package info.fingaz.vidclipper

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer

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

    private fun muxType(ext: String): Int = when (ext) {
        "webm" -> MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
        else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
    }

    private fun bufferFor(ex: MediaExtractor, t: Int): ByteBuffer {
        val fmt = ex.getTrackFormat(t)
        val cap = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
        return ByteBuffer.allocate(if (cap > 0) cap else 1 shl 22)
    }

    fun fastCut(ctx: Context, inUri: Uri, outFile: File, startUs: Long, endUs: Long, ext: String) {
        val ex = MediaExtractor()
        ctx.contentResolver.openFileDescriptor(inUri, "r")?.use { pfd ->
            ex.setDataSource(pfd.fileDescriptor)

            val mux = MediaMuxer(outFile.path, muxType(ext))
            val tracks = mutableListOf<Pair<Int, Int>>() // extractor track -> muxer track
            var vIndex = -1
            for (t in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(t).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    if (vIndex < 0) vIndex = t
                    tracks += t to mux.addTrack(ex.getTrackFormat(t))
                } else if (mime.startsWith("audio/")) {
                    tracks += t to mux.addTrack(ex.getTrackFormat(t))
                }
            }
            if (tracks.isEmpty()) {
                mux.release()
                ex.release()
                error("no audio/video tracks")
            }

            // A stream copy can only start on a sync sample: find the video
            // keyframe at or before startUs and cut both tracks there.
            var actualStart = startUs
            if (vIndex >= 0) {
                ex.selectTrack(vIndex)
                ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                if (ex.readSampleData(bufferFor(ex, vIndex), 0) >= 0 && ex.sampleTime >= 0) {
                    actualStart = ex.sampleTime
                }
            }

            mux.start()
            try {
                for ((t, muxTrack) in tracks) {
                    val buf = bufferFor(ex, t)
                    val info = MediaCodec.BufferInfo()
                    ex.selectTrack(t)
                    ex.seekTo(actualStart, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    while (true) {
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) break
                        val pts = ex.sampleTime
                        if (pts < actualStart) {
                            ex.advance()
                            continue
                        }
                        if (pts >= endUs) break
                        info.set(0, size, pts - actualStart, ex.sampleFlags)
                        buf.position(0)
                        buf.limit(size)
                        mux.writeSampleData(muxTrack, buf, info)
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
            var vT = -1
            var aT = -1
            for (t in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(t).getString(MediaFormat.KEY_MIME) ?: continue
                if (vT < 0 && mime.startsWith("video/")) vT = t
                if (aT < 0 && mime.startsWith("audio/")) aT = t
            }
            if (vT < 0) error("no video track")

            val dir = outFile.parentFile ?: ctx.cacheDir
            val vTmp = File(dir, "vid_track.mp4")
            val aTmp = File(dir, "aud_track.mp4")
            vTmp.delete()
            aTmp.delete()
            try {
                encodeTrack(ctx, inUri, vT, startUs, endUs, vTmp, false)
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
        } ?: error("cannot open $inUri")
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
        val ex = MediaExtractor()
        ctx.contentResolver.openFileDescriptor(inUri, "r")?.use { pfd ->
            ex.setDataSource(pfd.fileDescriptor)
            val inFmt = ex.getTrackFormat(track)
            ex.selectTrack(track)
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val dec = MediaCodec.createDecoderByType(inFmt.getString(MediaFormat.KEY_MIME)!!)
            dec.configure(inFmt, null, null, 0)
            dec.start()

            val encMime = if (audio) MediaFormat.MIMETYPE_AUDIO_AAC else MediaFormat.MIMETYPE_VIDEO_AVC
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
                    inFmt.getInteger(MediaFormat.KEY_WIDTH, 1280),
                    inFmt.getInteger(MediaFormat.KEY_HEIGHT, 720)
                ).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
                    setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
            }
            val enc = MediaCodec.createEncoderByType(encMime)
            enc.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()

            val mux = MediaMuxer(outFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxStarted = false
            var outTrack = -1
            var decEos = false
            var encEos = false
            var done = false
            val info = MediaCodec.BufferInfo()

            try {
                while (!done) {
                    // feed the decoder
                    if (!decEos && !encEos) {
                        val di = dec.dequeueInputBuffer(10_000)
                        if (di >= 0) {
                            val db = dec.getInputBuffer(di)!!
                            val size = ex.readSampleData(db, 0)
                            if (size < 0) {
                                dec.queueInputBuffer(di, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                decEos = true
                                enc.signalEndOfInputStream()
                                encEos = true
                            } else {
                                dec.queueInputBuffer(di, 0, size, ex.sampleTime, 0)
                                ex.advance()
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
                            enc.signalEndOfInputStream()
                            encEos = true
                        }
                        if (!encEos && pts >= startUs && pts < endUs) {
                            val ei = enc.dequeueInputBuffer(10_000)
                            if (ei >= 0) {
                                val src = dec.getOutputBuffer(r)!!
                                src.position(info.offset)
                                src.limit(info.offset + info.size)
                                val eb = enc.getInputBuffer(ei)!!
                                eb.position(0)
                                eb.put(src)
                                enc.queueInputBuffer(ei, 0, info.size, pts - startUs, 0)
                            }
                        }
                        dec.releaseOutputBuffer(r, false)
                        if (eosFrame) {
                            if (!encEos) {
                                enc.signalEndOfInputStream()
                                encEos = true
                            }
                            break
                        }
                    }
                    // encoder -> muxer
                    while (true) {
                        val r = enc.dequeueOutputBuffer(info, if (encEos) 10_000 else 0)
                        if (r == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            outTrack = mux.addTrack(enc.outputFormat)
                            mux.start()
                            muxStarted = true
                            continue
                        }
                        if (r < 0) break
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            enc.releaseOutputBuffer(r, false)
                            done = true
                            break
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxStarted) {
                            val ob = enc.getOutputBuffer(r)!!
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            mux.writeSampleData(outTrack, ob, info)
                        }
                        enc.releaseOutputBuffer(r, false)
                    }
                }
            } finally {
                runCatching { dec.stop() }
                dec.release()
                runCatching { enc.stop() }
                enc.release()
                if (muxStarted) runCatching { mux.stop() }
                mux.release()
                ex.release()
            }
        } ?: error("cannot open $inUri")
    }

    /** Copies the encoded video track (and optional audio track) into the final container. */
    private fun remux(videoFile: File, audioFile: File?, outFile: File, ext: String) {
        val exV = MediaExtractor()
        exV.setDataSource(videoFile.path)
        val mux = MediaMuxer(outFile.path, muxType(ext))
        val exA = audioFile?.let { f -> MediaExtractor().also { it.setDataSource(f.path) } }
        try {
            val vOut = mux.addTrack(exV.getTrackFormat(0))
            val aOut = if (exA != null) mux.addTrack(exA.getTrackFormat(0)) else -1
            mux.start()
            val info = MediaCodec.BufferInfo()
            fun copy(ex: MediaExtractor, outTrack: Int) {
                val buf = bufferFor(ex, 0)
                ex.selectTrack(0)
                while (true) {
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    info.set(0, size, ex.sampleTime, ex.sampleFlags)
                    buf.position(0)
                    buf.limit(size)
                    mux.writeSampleData(outTrack, buf, info)
                    ex.advance()
                }
            }
            copy(exV, vOut)
            if (exA != null && aOut >= 0) copy(exA, aOut)
        } finally {
            runCatching { mux.stop() }
            mux.release()
            exV.release()
            exA?.release()
        }
    }
}
