package dev.jordond.filmstrip.media3

import android.content.Context
import android.os.Build
import androidx.media3.transformer.Codec
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.media3.internal.encoder.EncoderColor
import dev.jordond.filmstrip.media3.internal.encoder.MeasuredEncoderColor
import dev.jordond.filmstrip.media3.internal.encoder.encoderFactory
import dev.jordond.filmstrip.media3.internal.encoder.pinnedEncoderFactory
import dev.jordond.filmstrip.transform.internal.encode.OPUS_SAMPLE_RATE
import dev.jordond.filmstrip.transform.internal.encode.audioBlockFrames
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.longs.shouldBeInRange
import kotlin.test.Test

class OpusEncoderFlushMediaTest {
  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun anEncoderKeepsEveryFrameItWasFedAndTheirPreSkip() {
    assertSoftly {
      STREAMS.forEach { frames ->
        val encoded = encodeOpus(frames, exportFactory()) { TONE_LEVEL }
        val block = checkNotNull(audioBlockFrames(AudioCodec.Opus, OPUS_SAMPLE_RATE))
        val needed = (frames + encoded.preSkip + block - 1) / block
        withClue(
          "$frames frames made ${encoded.packets} packets on ${encoded.name}, pre-skip ${encoded.preSkip}, " +
            "encoder delay ${encoded.encoderDelay}, API ${Build.VERSION.SDK_INT}",
        ) {
          encoded.packets.toLong() shouldBeInRange needed..needed + 1
        }
      }
    }
  }

  private fun exportFactory(): Codec.EncoderFactory =
    EncoderColor(
      encoderFactory(context, null, null, null),
      { encoder -> pinnedEncoderFactory(context, encoder, null, null, null) },
      MeasuredEncoderColor.Device,
    )

  private companion object {
    val STREAMS = listOf(480, 960, 1_440, 6_960, 48_000, 137_143)
    const val TONE_LEVEL: Short = 8_000
  }
}
