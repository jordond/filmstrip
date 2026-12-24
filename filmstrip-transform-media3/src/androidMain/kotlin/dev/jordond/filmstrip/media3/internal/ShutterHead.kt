package dev.jordond.filmstrip.media3.internal

import android.content.Context
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.media3.internal.alpha.joinsAlphaPlane
import dev.jordond.filmstrip.media3.internal.preview.HELD_WITHOUT_REFERENCE
import dev.jordond.filmstrip.media3.internal.preview.MEDIA3_DROPS_IN_A_ROW
import dev.jordond.filmstrip.transform.internal.FootageAlpha
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.shutterReference
import dev.jordond.filmstrip.transform.internal.shutterScale
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import dev.jordond.filmstrip.geometry.Size as FrameSize

internal class ShutterHead(
  val frames: Media3HandedFrames,
  val alpha: FootageAlpha,
  shutter: Duration,
  val hidden: HiddenFrames? = null,
  val drawsSkipped: Boolean = false,
  val waiting: HiddenFrames? = null,
) : GlEffect {
  @Volatile
  var shutter: Duration = shutter
    private set

  @Volatile
  var kept: Set<Int> = emptySet()

  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    check(!useHdr) { "An effect that blurs motion is never drawn into an HDR pipeline." }
    return ShutterHeadProgram(this)
  }

  fun swapTo(next: ShutterHead): SlotSwap? =
    if (next.frames == frames && next.alpha == alpha) SlotSwap { shutter = next.shutter } else null
}

internal data class Media3HandedFrames(
  val startUs: Long,
  val writtenUs: List<Long>,
  val times: List<Duration>,
  val clipStart: Duration,
  val toleranceUs: Long,
  val singleInputHiddenFrames: Int? = null,
  val fedUs: List<Long> = writtenUs,
) {
  fun indexAt(compositionUs: Long): Int? {
    val into = compositionUs - startUs
    val found = writtenUs.binarySearch(into)
    if (found >= 0) return found
    val after = -found - 1
    return listOf(after - 1, after)
      .filter { it in writtenUs.indices && abs(writtenUs[it] - into) <= toleranceUs }
      .minByOrNull { abs(writtenUs[it] - into) }
  }

  fun referenceOf(index: Int): Int? = shutterReference(times, index, clipStart)

  fun seekReferenceOf(index: Int): Int? {
    val reference = referenceOf(index) ?: return null
    return maxOf(reference, index - (singleInputHiddenFrames ?: return reference))
  }

  fun keptReferenceOf(
    index: Int,
    kept: Set<Int>,
  ): Int? = listOfNotNull(referenceOf(index), seekReferenceOf(index)).firstOrNull { it in kept }

  fun drawnReferenceOf(
    index: Int,
    kept: Set<Int>,
  ): Int? {
    val reference = referenceOf(index) ?: return null
    return keptReferenceOf(index, kept)
      ?: (reference - 1 downTo 0)
        .takeWhile { index - it <= MEDIA3_DROPS_IN_A_ROW + 1 || times[index] - times[it] <= SHUTTER_REACH }
        .firstOrNull { it in kept && times[it] >= clipStart }
  }

  fun waitsForNext(
    index: Int,
    kept: Set<Int>,
    heldInARow: Int,
  ): Boolean {
    if (referenceOf(index) == null || drawnReferenceOf(index, kept) != null) return false
    if (heldInARow >= HELD_WITHOUT_REFERENCE) return false
    val next = writtenUs.getOrNull(index + 1) ?: return false
    return (next - writtenUs[index]).microseconds <= SHUTTER_REACH
  }

  fun writtenRangeUs(index: Int): LongRange {
    val from = startUs + writtenUs[index] - toleranceUs
    val until = writtenUs.getOrNull(index + 1)?.let { startUs + it - toleranceUs } ?: Long.MAX_VALUE
    return from..<until
  }
}

internal fun ResolvedClip.shutterHead(
  shown: ShownFrames?,
  startsAt: Duration,
  toleranceUs: Long,
  hidden: HiddenFrames? = null,
  drawsSkipped: Boolean = false,
  waiting: HiddenFrames? = null,
): ShutterHead? {
  val shutter = shutter ?: return null
  if (shown == null) return null
  val alpha =
    when {
      info.video?.hasAlpha != true -> FootageAlpha.Opaque
      joinsAlphaPlane -> FootageAlpha.Straight
      else -> FootageAlpha.Premultiplied
    }
  val frames =
    Media3HandedFrames(
      startUs = startsAt.inWholeMicroseconds,
      writtenUs = shown.writtenUs,
      times = DurationList(shown.positionsUs.packed(), shown.opens),
      clipStart = start,
      toleranceUs = toleranceUs,
      singleInputHiddenFrames = SINGLE_INPUT_HIDDEN_FRAMES.takeIf { hidden != null },
      fedUs = shown.outputsUs,
    )
  return ShutterHead(frames, alpha, shutter, hidden, drawsSkipped, waiting)
}

private class ShutterHeadProgram(
  private val head: ShutterHead,
) : BaseGlShaderProgram(false, 1) {
  private val frames = head.frames
  private val blur =
    try {
      MotionBlur(head.alpha)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
  private var size = FrameSize(1, 1)
  private var lastIndex = NONE
  private var lastUs = 0L
  private var heldInARow = 0

  init {
    head.kept = emptySet()
  }

  override fun configure(
    inputWidth: Int,
    inputHeight: Int,
  ): Size {
    size = FrameSize(inputWidth, inputHeight)
    return Size(inputWidth, inputHeight)
  }

  override fun queueInputFrame(
    glObjectsProvider: GlObjectsProvider,
    inputTexture: GlTextureInfo,
    presentationTimeUs: Long,
  ) {
    if (head.hidden?.hides(presentationTimeUs) != true) {
      super.queueInputFrame(glObjectsProvider, inputTexture, presentationTimeUs)
      return
    }
    try {
      indexOf(presentationTimeUs)?.let {
        keep(it, inputTexture.texId, FrameSize(inputTexture.width, inputTexture.height))
        head.hidden.kept()
      }
      inputListener.onInputFrameProcessed(inputTexture)
      inputListener.onReadyToAcceptInputFrame()
    } catch (e: GlUtil.GlException) {
      onError(e)
    }
  }

  override fun drawFrame(
    inputTexId: Int,
    presentationTimeUs: Long,
  ) {
    try {
      val shown = indexOf(presentationTimeUs)
      if (shown != null) keep(shown, inputTexId, size)
      if (shown != null) waitOrShow(shown)
      val index = shown ?: frames.indexAt(presentationTimeUs).takeIf { head.drawsSkipped }
      val reference = index?.let { frames.drawnReferenceOf(it, blur.kept) }
      if (index == null || reference == null) {
        blur.copy(inputTexId)
      } else {
        val scale = shutterScale(head.shutter, frames.times[index], frames.times[reference])
        blur.draw(inputTexId, index, reference, scale.toFloat())
      }
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e, presentationTimeUs)
    }
  }

  override fun release() {
    super.release()
    head.kept = emptySet()
    head.waiting?.forget(this)
    try {
      blur.release()
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
  }

  private fun keep(
    index: Int,
    frame: Int,
    size: FrameSize,
  ) {
    blur.keep(index, frame, size)
    head.kept = blur.kept
  }

  private fun waitOrShow(index: Int) {
    val waiting = head.waiting ?: return
    if (waiting.playing && frames.waitsForNext(index, blur.kept, heldInARow)) {
      heldInARow++
      waiting.wait(this, frames.writtenRangeUs(index))
    } else {
      heldInARow = 0
      waiting.show(this, frames.writtenRangeUs(index).first)
    }
  }

  private fun indexOf(presentationTimeUs: Long): Int? {
    val index = frames.indexAt(presentationTimeUs) ?: return null
    if (index == lastIndex && presentationTimeUs > lastUs) return null
    lastIndex = index
    lastUs = presentationTimeUs
    return index
  }
}

internal const val SINGLE_INPUT_HIDDEN_FRAMES = 1

private const val NONE = -1
