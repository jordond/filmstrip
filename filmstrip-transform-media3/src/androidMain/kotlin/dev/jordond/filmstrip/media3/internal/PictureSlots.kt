package dev.jordond.filmstrip.media3.internal

import android.content.Context
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.PassthroughShaderProgram
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import kotlin.math.roundToLong

internal class PictureSlots(
  val startUs: Long,
  val firstSlot: Long,
  val slots: Int,
  val rate: FrameRate,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = PictureSlotsProgram(startUs, firstSlot, slots, rate)

  override fun equals(other: Any?): Boolean =
    other is PictureSlots &&
      startUs == other.startUs &&
      firstSlot == other.firstSlot &&
      slots == other.slots &&
      rate == other.rate

  override fun hashCode(): Int = ((startUs.hashCode() * 31 + firstSlot.hashCode()) * 31 + slots) * 31 + rate.hashCode()

  override fun toString(): String = "PictureSlots(startUs=$startUs, firstSlot=$firstSlot, slots=$slots, rate=$rate)"
}

internal class PictureSlotsProgram(
  private val startUs: Long,
  private val firstSlot: Long,
  private val slots: Int,
  private val rate: FrameRate,
) : PassthroughShaderProgram() {
  private val wholeRate = rate.wholeRateAtOrAbove
  private val opensAt = outputSlotTime(firstSlot, rate)

  override fun queueInputFrame(
    glObjectsProvider: GlObjectsProvider,
    inputTexture: GlTextureInfo,
    presentationTimeUs: Long,
  ) {
    val index = ((presentationTimeUs - startUs) * wholeRate / MICROS_PER_SECOND.toDouble()).roundToLong()
    if (index !in 0 until slots) {
      inputListener.onInputFrameProcessed(inputTexture)
      inputListener.onReadyToAcceptInputFrame()
      return
    }
    val intoItem = (outputSlotTime(firstSlot + index, rate) - opensAt).inWholeMicroseconds
    super.queueInputFrame(glObjectsProvider, inputTexture, startUs + intoItem)
  }
}

internal val FrameRate.wholeRateAtOrAbove: Int
  get() = ((numerator.toLong() + denominator - 1) / denominator).toInt()

private const val MICROS_PER_SECOND = 1_000_000L
