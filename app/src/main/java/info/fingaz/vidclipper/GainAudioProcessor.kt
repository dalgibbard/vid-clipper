package info.fingaz.vidclipper

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Scales 16-bit PCM samples by a linear [gain] (0 = silence, 1 = unchanged,
 * 2 = +6 dB). Values are hard-clipped to the 16-bit range.
 */
@OptIn(UnstableApi::class)
internal class GainAudioProcessor(private val gain: Float) : BaseAudioProcessor() {

    private val linear: Float = gain.coerceIn(0f, 4f)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return AudioProcessor.AudioFormat(
            inputAudioFormat.sampleRate, inputAudioFormat.channelCount, C.ENCODING_PCM_16BIT
        )
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        val out = replaceOutputBuffer(remaining)
        while (inputBuffer.remaining() >= 2) {
            val s = inputBuffer.getShort()
            val v = (s * linear).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out.putShort(v.toShort())
        }
        if (inputBuffer.hasRemaining()) inputBuffer.get() // odd trailing byte: drop
        out.flip()
    }
}
