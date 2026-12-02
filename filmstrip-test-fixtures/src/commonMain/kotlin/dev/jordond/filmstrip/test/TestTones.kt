package dev.jordond.filmstrip.test

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.audio.AudioEffectSpec
import dev.jordond.filmstrip.audio.AudioKernel
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.AudioFormat
import kotlin.math.PI
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.DurationUnit

@Poko
public class TestTones(
  public val frequenciesHz: List<Int>,
  public val amplitude: Float,
  public val length: Duration,
) : AudioEffectSpec {
  override val id: EffectId get() = ID

  public fun newKernel(format: AudioFormat): AudioKernel = TonesKernel(format, this)

  public companion object {
    public val ID: EffectId = EffectId("test.tones")
  }
}

private class TonesKernel(
  private val format: AudioFormat,
  private val tones: TestTones,
) : AudioKernel() {
  private val frames = (tones.length.toDouble(DurationUnit.SECONDS) * format.sampleRate).toLong()

  override fun process(
    buffer: FloatArray,
    frames: Int,
    position: Long,
  ) {
    for (frame in 0 until frames) {
      val at = position + frame
      var sample = 0.0
      if (at < this.frames) {
        for (hz in tones.frequenciesHz) sample += sin(2 * PI * hz * at / format.sampleRate)
      }
      val value = (tones.amplitude * sample).toFloat()
      for (channel in 0 until format.channelCount) buffer[frame * format.channelCount + channel] = value
    }
  }
}
