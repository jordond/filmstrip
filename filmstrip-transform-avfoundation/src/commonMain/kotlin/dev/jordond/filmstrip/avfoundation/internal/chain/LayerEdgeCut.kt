package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGAffineTransformMakeTranslation
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIImage

@OptIn(ExperimentalForeignApi::class, ExperimentalFilmstripApi::class)
internal fun CIImage.cutToEdge(
  kind: TransitionKind,
  sense: LayerEdgeSense,
  progress: Double,
  scissor: PixelRect,
  size: Size,
): CIImage {
  val from = kind.edge()
  val horizontal = from == TransitionEdge.Start || from == TransitionEdge.End
  val extent = if (horizontal) scissor.width else scissor.height
  val span = layerEdgeSpanOf(kind, from, sense, progress, extent)
  if (span.length <= 0) return CIImage(color = CIColor.clearColor).imageByCroppingToRect(scissor.inCoreImage(size))
  val source = span.start - span.shift
  val cut =
    if (horizontal) {
      croppedAcross((scissor.left + source).toDouble(), span.length.toDouble(), horizontal = true)
    } else {
      croppedAcross((size.height - (scissor.top + source + span.length)).toDouble(), span.length.toDouble(), false)
    }
  if (span.shift == 0) return cut
  val shift = span.shift.toDouble()
  return cut.imageByApplyingTransform(
    if (horizontal) CGAffineTransformMakeTranslation(shift, 0.0) else CGAffineTransformMakeTranslation(0.0, -shift),
  )
}

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.croppedAcross(
  at: Double,
  length: Double,
  horizontal: Boolean,
): CIImage {
  val (x, y, width, height) = extent.useContents { listOf(origin.x, origin.y, size.width, size.height) }
  return imageByCroppingToRect(
    if (horizontal) CGRectMake(at, y, length, height) else CGRectMake(x, at, width, length),
  )
}

@OptIn(ExperimentalFilmstripApi::class)
private fun TransitionKind.edge(): TransitionEdge =
  when (this) {
    is TransitionKind.Wipe -> from
    is TransitionKind.Slide -> from
    is TransitionKind.Push -> from
    else -> error("No edge for transition kind $this.")
  }

internal fun ClipSpan.beneathEdgeAt(slot: Long): ResolvedTransition? =
  listOfNotNull(transitionIn, transitionOut).firstOrNull { slot in it.slots && it.partner is TransitionPartner.Beneath }

internal fun PixelRect.normalizedIn(size: Size): NormalizedRect =
  NormalizedRect(
    left.toFloat() / size.width,
    top.toFloat() / size.height,
    right.toFloat() / size.width,
    bottom.toFloat() / size.height,
  )

@OptIn(ExperimentalForeignApi::class)
internal fun PixelRect.inCoreImage(size: Size): CValue<CGRect> =
  CGRectMake(left.toDouble(), (size.height - bottom).toDouble(), width.toDouble(), height.toDouble())

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.mixedInRect(
  later: CIImage,
  edge: ResolvedTransition,
  progress: Double,
  scissor: PixelRect,
  state: ChainSnapshot,
): CIImage {
  val rect = scissor.inCoreImage(state.output.size)
  val (x, y) = rect.useContents { origin.x to origin.y }
  val toOrigin = CGAffineTransformMakeTranslation(-x, -y)
  val mixed =
    imageByApplyingTransform(toOrigin).mixedInto(
      later.imageByApplyingTransform(toOrigin),
      edge,
      progress,
      Size(scissor.width, scissor.height),
      state.encodedTransfer,
    )
  return mixed.imageByApplyingTransform(CGAffineTransformMakeTranslation(x, y)).imageByCroppingToRect(rect)
}
