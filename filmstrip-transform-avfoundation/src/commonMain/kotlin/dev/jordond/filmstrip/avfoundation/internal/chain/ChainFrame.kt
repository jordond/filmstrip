package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.color.linearDimGain
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.FrameInfo
import dev.jordond.filmstrip.effects.spatial.blurredOnSignal
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.geometry.CanvasPlacement
import dev.jordond.filmstrip.transform.internal.geometry.backgroundGain
import dev.jordond.filmstrip.transform.internal.geometry.blurPlan
import dev.jordond.filmstrip.transform.internal.geometry.coverScale
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGAffineTransformConcat
import platform.CoreGraphics.CGAffineTransformMakeRotation
import platform.CoreGraphics.CGAffineTransformMakeScale
import platform.CoreGraphics.CGAffineTransformMakeTranslation
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIImage
import platform.CoreImage.CIVector
import kotlin.math.PI
import kotlin.math.roundToInt

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.rotated(degrees: Int): CIImage {
  if (degrees % FULL_TURN == 0) return this
  return imageByApplyingTransform(CGAffineTransformMakeRotation(degrees * PI / STRAIGHT_ANGLE)).atOrigin()
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.fittedTo(
  size: Size,
  rect: NormalizedRect,
  fill: Fill,
  transfer: HdrTransfer?,
  colorSpace: ColorSpace,
  inCodes: Boolean = false,
): CIImage {
  val frame = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble())
  val background = fillImage(fill, size, transfer, colorSpace).imageByCroppingToRect(frame)
  val laid = laidAt(size, rect)
  if (inCodes) return laid.blendedInCodes(background) { imageByCompositingOverImage(it) }
  return laid.imageByCompositingOverImage(background)
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.laidAt(
  size: Size,
  rect: NormalizedRect,
): CIImage {
  val width = size.width.toDouble()
  val height = size.height.toDouble()
  val laid =
    extent
      .useContents {
        if (this.size.width <= 0.0 || this.size.height <= 0.0) return@useContents null
        placing(origin.x, origin.y, this.size.width, this.size.height, rect, width, height)
      }?.let(::imageByApplyingTransform) ?: this
  return laid.imageByCroppingToRect(CGRectMake(0.0, 0.0, width, height))
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.inCanvas(
  canvas: CanvasPlacement,
  bars: CIColor,
): CIImage =
  extent.useContents {
    if (this.size.width <= 0.0 || this.size.height <= 0.0) return@useContents this@inCanvas
    val canvasHeight = this.size.height
    val canvasWidth = canvasHeight * canvas.aspect
    val transform =
      placing(
        origin.x,
        origin.y,
        this.size.width,
        this.size.height,
        canvas.contentInCanvas,
        canvasWidth,
        canvasHeight,
      )
    this@inCanvas
      .imageByApplyingTransform(transform)
      .imageByCompositingOverImage(CIImage(color = bars))
      .imageByCroppingToRect(CGRectMake(0.0, 0.0, canvasWidth, canvasHeight))
  }

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.withBlackBars(): CIImage =
  imageByApplyingFilter(
    "CIBlendWithAlphaMask",
    mapOf(
      "inputBackgroundImage" to CIImage(color = CIColor.blackColor).imageByCroppingToRect(extent),
      "inputMaskImage" to this,
    ),
  ).imageByCroppingToRect(extent)

@OptIn(ExperimentalForeignApi::class)
private fun placing(
  x: Double,
  y: Double,
  width: Double,
  height: Double,
  rect: NormalizedRect,
  frameWidth: Double,
  frameHeight: Double,
) = CGAffineTransformConcat(
  CGAffineTransformConcat(
    CGAffineTransformMakeTranslation(-x, -y),
    CGAffineTransformMakeScale(frameWidth * rect.width / width, frameHeight * rect.height / height),
  ),
  CGAffineTransformMakeTranslation(frameWidth * rect.left, frameHeight * (1.0 - rect.bottom)),
)

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.over(
  background: CIImage,
  mask: CIImage,
  size: Size,
  inCodes: Boolean = false,
): CIImage {
  val rect = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble())
  val blend: CIImage.(CIImage) -> CIImage = {
    imageByUnpremultiplyingAlpha()
      .imageByApplyingFilter("CIBlendWithAlphaMask", mapOf("inputBackgroundImage" to it, "inputMaskImage" to mask))
      .imageBySettingAlphaOneInExtent(rect)
  }
  val cropped = background.imageByCroppingToRect(rect)
  return if (inCodes) blendedInCodes(cropped) { imageByCompositingOverImage(it) } else blend(cropped)
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.fillImage(
  fill: Fill,
  size: Size,
  transfer: HdrTransfer?,
  colorSpace: ColorSpace,
): CIImage =
  when (val arm = fill) {
    is Fill.Solid -> CIImage(color = fillCIColor(arm.color, transfer))
    is Fill.Blurred -> blurredCover(size, arm, transfer, colorSpace)
  }

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.blurredCover(
  size: Size,
  blur: Fill.Blurred,
  transfer: HdrTransfer?,
  colorSpace: ColorSpace,
): CIImage {
  if (coverOf(size) == null) return CIImage(color = CIColor.blackColor)
  val extent = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble())
  val plan = blur.blurPlan(size)

  fun cover(signal: CIImage): CIImage = signal.coverOf(size) ?: signal
  if (transfer != null) {
    return blurredOnSignal(plan, extent, transfer, ColorSpace.Bt2020, blur.backgroundGain, ::cover).opaque()
  }
  val blurred = blurredOnSignal(plan, extent, null, colorSpace, gain = 1f, prepare = ::cover).opaque()
  return if (blur.dim <= 0f) blurred else blurred.dimmed(blur.dim)
}

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.opaque(): CIImage =
  imageByApplyingFilter(
    "CIColorMatrix",
    mapOf(
      "inputAVector" to CIVector.vectorWithX(0.0, 0.0, 0.0, 0.0),
      "inputBiasVector" to CIVector.vectorWithX(0.0, 0.0, 0.0, 1.0),
    ),
  ).imageByCroppingToRect(extent)

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.coverOf(size: Size): CIImage? {
  val width = size.width.toDouble()
  val height = size.height.toDouble()
  val (x, y, sourceWidth, sourceHeight) =
    extent.useContents { listOf(origin.x, origin.y, this.size.width, this.size.height) }
  if (sourceWidth <= 0.0 || sourceHeight <= 0.0) return null

  val scale = coverScale(Size(sourceWidth.roundToInt(), sourceHeight.roundToInt()), size).toDouble()
  val centring =
    CGAffineTransformMakeTranslation(
      width / 2.0 - (x + sourceWidth / 2.0) * scale,
      height / 2.0 - (y + sourceHeight / 2.0) * scale,
    )
  return imageByClampingToExtent()
    .imageByApplyingTransform(CGAffineTransformConcat(CGAffineTransformMakeScale(scale, scale), centring))
    .imageByCroppingToRect(CGRectMake(0.0, 0.0, width, height))
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.dimmed(dim: Float): CIImage {
  val scale = linearDimGain(dim).toDouble()
  return imageByApplyingFilter(
    "CIColorMatrix",
    mapOf(
      "inputRVector" to CIVector.vectorWithX(scale, 0.0, 0.0, 0.0),
      "inputGVector" to CIVector.vectorWithX(0.0, scale, 0.0, 0.0),
      "inputBVector" to CIVector.vectorWithX(0.0, 0.0, scale, 0.0),
    ),
  )
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.cleared(): CIImage = CIImage(color = CIColor.clearColor).imageByCroppingToRect(extent)

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.atOrigin(): CIImage =
  extent.useContents {
    this@atOrigin.imageByApplyingTransform(CGAffineTransformMakeTranslation(-origin.x, -origin.y))
  }

internal fun TransitionEdge.extentIn(size: Size): Int =
  when (this) {
    TransitionEdge.Start, TransitionEdge.End -> size.width
    TransitionEdge.Top, TransitionEdge.Bottom -> size.height
  }

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.wipedInto(
  later: CIImage,
  from: TransitionEdge,
  edgePx: Int,
  size: Size,
): CIImage = movedInto(later, from, edgePx, size, laterMoves = false, earlierMoves = false)

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.slidInto(
  later: CIImage,
  from: TransitionEdge,
  offsetPx: Int,
  size: Size,
): CIImage = movedInto(later, from, offsetPx, size, laterMoves = true, earlierMoves = false)

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.pushedInto(
  later: CIImage,
  from: TransitionEdge,
  offsetPx: Int,
  size: Size,
): CIImage = movedInto(later, from, offsetPx, size, laterMoves = true, earlierMoves = true)

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.movedInto(
  later: CIImage,
  from: TransitionEdge,
  px: Int,
  size: Size,
  laterMoves: Boolean,
  earlierMoves: Boolean,
): CIImage {
  val (dx, dy) = from.travel()
  val laterShift = if (laterMoves) px - from.extentIn(size) else 0
  val earlierShift = if (earlierMoves) px else 0
  val frame = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble())
  val incoming = later.shiftedBy(dx * laterShift, dy * laterShift).imageByCroppingToRect(from.revealed(px, size))
  val outgoing = shiftedBy(dx * earlierShift, dy * earlierShift).imageByCroppingToRect(frame)
  return incoming.imageByCompositingOverImage(outgoing)
}

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.shiftedBy(
  dx: Int,
  dy: Int,
): CIImage =
  if (dx == 0 && dy == 0) {
    this
  } else {
    imageByApplyingTransform(CGAffineTransformMakeTranslation(dx.toDouble(), dy.toDouble()))
  }

private fun TransitionEdge.travel(): Pair<Int, Int> =
  when (this) {
    TransitionEdge.Start -> 1 to 0
    TransitionEdge.End -> -1 to 0
    TransitionEdge.Top -> 0 to -1
    TransitionEdge.Bottom -> 0 to 1
  }

@OptIn(ExperimentalForeignApi::class)
private fun TransitionEdge.revealed(
  px: Int,
  size: Size,
) = when (this) {
  TransitionEdge.Start -> CGRectMake(0.0, 0.0, px.toDouble(), size.height.toDouble())
  TransitionEdge.End -> CGRectMake((size.width - px).toDouble(), 0.0, px.toDouble(), size.height.toDouble())
  TransitionEdge.Top -> CGRectMake(0.0, (size.height - px).toDouble(), size.width.toDouble(), px.toDouble())
  TransitionEdge.Bottom -> CGRectMake(0.0, 0.0, size.width.toDouble(), px.toDouble())
}

private const val STRAIGHT_ANGLE = 180.0
private const val FULL_TURN = 360

@OptIn(ExperimentalForeignApi::class)
internal fun FrameInfo.measuring(
  image: CIImage,
  attributes: Attributes,
): FrameInfo {
  val input =
    image.extent.useContents {
      if (size.width.isFinite() && size.height.isFinite() && size.width >= 1.0 && size.height >= 1.0) {
        Size(size.width.roundToInt(), size.height.roundToInt())
      } else {
        null
      }
    }
  if (input == null || input == attributes.inputSize) return this
  val layoutScale = attributes.layoutSize.height.toDouble() / attributes.inputSize.height
  val measured =
    Attributes(
      inputSize = input,
      outputSize = attributes.outputSize,
      layoutSize =
        Size(
          (input.width * layoutScale).roundToInt().coerceAtLeast(1),
          (input.height * layoutScale).roundToInt().coerceAtLeast(1),
        ),
      colorSpace = attributes.colorSpace,
      hdrTransfer = attributes.hdrTransfer,
      frameRate = attributes.frameRate,
      span = attributes.span,
      previewClock = attributes.previewClock,
      opaque = NormalizedRect.Full,
      storedSize = input,
    )
  return FrameInfo(measured, compositionTime)
}
