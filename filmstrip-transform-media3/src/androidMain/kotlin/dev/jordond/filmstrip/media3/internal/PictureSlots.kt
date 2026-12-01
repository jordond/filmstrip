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

/**
 * Moves the frames media3 generates for a held picture onto the slots of the output grid.
 *
 * media3 generates a picture's frames at the whole rate it is handed, [wholeRateAtOrAbove], evenly over the item. Each
 * frame is matched to its index by how far it sits past [startUs] and handed on at the slot of the same index, counted
 * from [firstSlot]. A frame past the item's last slot is given straight back. At a whole rate that moves each frame by
 * the rounding between media3's stamp and the slot, at a fractional rate by up to a frame per thousand.
 *
 * @property startUs Where the item starts on the composition's timeline, in microseconds.
 * @property firstSlot The slot the item opens on.
 * @property slots How many slots the item covers.
 * @property rate The output frame rate.
 */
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

/**
 * Runs one [PictureSlots], handing each frame on once at its slot.
 */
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

/**
 * The whole rate media3 is handed for an output at this rate, the rate itself or the next whole one above it.
 *
 * media3's limit: an edited item takes its frame rate as a whole number. A video holds it as a cap, so a fractional
 * output keeps every frame slot placement picks. A picture is generated at it, and [PictureSlots] places those frames.
 */
internal val FrameRate.wholeRateAtOrAbove: Int
  get() = ((numerator.toLong() + denominator - 1) / denominator).toInt()

private const val MICROS_PER_SECOND = 1_000_000L
