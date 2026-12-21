package dev.jordond.filmstrip.media3.internal

import android.content.Context
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.PassthroughShaderProgram
import dev.jordond.filmstrip.media.FrameRate
import kotlin.concurrent.Volatile
import kotlin.math.abs

internal class SlotRepeat(
  val repeatsUs: Map<Long, List<Long>>,
  val startUs: Long,
  val toleranceUs: Long,
  val pin: SlotPin? = null,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = SlotRepeatProgram(repeatsUs, startUs, toleranceUs, pin)

  override fun equals(other: Any?): Boolean =
    other is SlotRepeat && repeatsUs == other.repeatsUs && startUs == other.startUs && toleranceUs == other.toleranceUs

  override fun hashCode(): Int = 31 * (31 * repeatsUs.hashCode() + startUs.hashCode()) + toleranceUs.hashCode()

  override fun toString(): String = "SlotRepeat(startUs=$startUs, repeats=${repeatsUs.size})"
}

internal class SlotPin {
  @Volatile
  var atUs: Long? = null

  @Volatile
  var dropsAhead: Boolean = false

  @Volatile
  var stream: Int = 0
}

internal fun slotRepeatToleranceUs(frameRate: FrameRate): Long =
  MICROS_PER_SECOND * frameRate.denominator / frameRate.numerator / 4

internal class SlotRepeatProgram(
  repeatsUs: Map<Long, List<Long>>,
  private val startUs: Long,
  private val toleranceUs: Long,
  private val pin: SlotPin? = null,
) : PassthroughShaderProgram() {
  private val keys = repeatsUs.keys.sorted().toLongArray()
  private val repeats = keys.map { repeatsUs.getValue(it) }
  private var handedOn = 0
  private var flushedStream = pin?.stream ?: 0
  private var released = false

  override fun queueInputFrame(
    glObjectsProvider: GlObjectsProvider,
    inputTexture: GlTextureInfo,
    presentationTimeUs: Long,
  ) {
    val slots = listOf(presentationTimeUs) + repeatsOf(presentationTimeUs - startUs).map { startUs + it }
    val held = pin?.atUs
    val pinned = held?.let { slots.firstOrNull { abs(it - held) <= toleranceUs } }
    if (pinned == null && held != null && pin.dropsAhead && slots.first() > held + toleranceUs) {
      inputListener.onInputFrameProcessed(inputTexture)
      inputListener.onReadyToAcceptInputFrame()
      return
    }
    val handOn = if (pinned != null) listOf(pinned) else slots
    handedOn = handOn.size
    handOn.forEach { super.queueInputFrame(glObjectsProvider, inputTexture, it) }
  }

  override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
    if (released) return
    if (pin != null && pin.stream != flushedStream) return
    if (--handedOn == 0) super.releaseOutputFrame(outputTexture)
  }

  override fun release() {
    released = true
    super.release()
  }

  override fun flush() {
    handedOn = 0
    flushedStream = pin?.stream ?: 0
    super.flush()
  }

  private fun repeatsOf(intoUs: Long): List<Long> {
    val found = keys.binarySearch(intoUs)
    if (found >= 0) return repeats[found]
    val after = -found - 1
    val nearest = listOf(after - 1, after).filter { it in keys.indices }.minByOrNull { abs(keys[it] - intoUs) }
    return if (nearest != null && abs(keys[nearest] - intoUs) <= toleranceUs) repeats[nearest] else emptyList()
  }
}

private const val MICROS_PER_SECOND = 1_000_000L
