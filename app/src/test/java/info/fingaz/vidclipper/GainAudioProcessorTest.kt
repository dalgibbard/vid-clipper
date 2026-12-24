package info.fingaz.vidclipper

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GainAudioProcessorTest {

    private fun pcm16(vararg samples: Short): ByteBuffer {
        val b = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        for (s in samples) b.putShort(s)
        b.flip()
        return b
    }

    @Test
    fun scalesSamplesByGain() {
        val p = GainAudioProcessor(0.5f)
        val fmt = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        val outFmt = p.configure(fmt)
        assertEquals(C.ENCODING_PCM_16BIT, outFmt.encoding)
        assertEquals(44100, outFmt.sampleRate)
        assertEquals(2, outFmt.channelCount)
        assertTrue(p.isActive)
        p.flush()
        p.queueInput(pcm16(1000, -2000, 32767, -32768))
        val out = p.getOutput()
        assertEquals((500).toShort(), out.getShort())
        assertEquals((-1000).toShort(), out.getShort())
        assertEquals((16383).toShort(), out.getShort())
        assertEquals((-16384).toShort(), out.getShort())
        assertFalse(out.hasRemaining())
    }

    @Test
    fun boostClipsTo16BitRange() {
        val p = GainAudioProcessor(2f)
        p.configure(AudioProcessor.AudioFormat(48000, 1, C.ENCODING_PCM_16BIT))
        p.flush()
        p.queueInput(pcm16(30000, -30000, 1000))
        val out = p.getOutput()
        assertEquals(Short.MAX_VALUE, out.getShort())
        assertEquals(Short.MIN_VALUE, out.getShort())
        assertEquals(2000.toShort(), out.getShort())
    }

    @Test
    fun handlesZeroGainAndOddTrailingByte() {
        val p = GainAudioProcessor(0f)
        p.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        p.flush()
        val b = ByteBuffer.allocateDirect(3).order(ByteOrder.nativeOrder())
        b.putShort(5000).put(7.toByte())
        b.flip()
        p.queueInput(b)
        val out = p.getOutput()
        assertTrue(out.hasRemaining())
        assertEquals(0, out.getShort().toInt())
    }

    @Test
    fun rejectsNon16BitInput() {
        val p = GainAudioProcessor(1f)
        val t = runCatching {
            p.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_FLOAT))
        }.exceptionOrNull()
        assertTrue(t is AudioProcessor.UnhandledAudioFormatException)
    }

    @Test
    fun endOfStreamPropagates() {
        val p = GainAudioProcessor(1f)
        p.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        p.flush()
        p.queueEndOfStream()
        assertTrue(p.isEnded)
    }
}
