package dev.jordond.filmstrip.media3.internal

import android.content.Context
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.PassthroughShaderProgram
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import kotlin.time.Duration.Companion.microseconds

internal class SlotTimes(
  val rate: FrameRate,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = SlotTimesProgram(rate)

  override fun equals(other: Any?): Boolean = other is SlotTimes && rate == other.rate

  override fun hashCode(): Int = rate.hashCode()

  override fun toString(): String = "SlotTimes(rate=$rate)"
}

internal class SlotTimesProgram(
  private val rate: FrameRate,
) : PassthroughShaderProgram() {
  override fun queueInputFrame(
    glObjectsProvider: GlObjectsProvider,
    inputTexture: GlTextureInfo,
    presentationTimeUs: Long,
  ) {
    val slot = outputSlotOf(presentationTimeUs.microseconds, rate)
    super.queueInputFrame(glObjectsProvider, inputTexture, outputSlotTime(slot, rate).inWholeMicroseconds)
  }
}
