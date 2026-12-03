package dev.jordond.filmstrip.compose

import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.jordond.filmstrip.geometry.Size
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Size as ComposeSize

/**
 * The rectangle a frame of [source] pixels fills inside [available], for [contentScale] and [alignment].
 *
 * Every [VideoSurface] places its picture here, and a crop box or a stage drawn over the surface reads the same
 * rectangle, so chrome and picture line up for every scale. The size comes from
 * [ContentScale.computeScaleFactor] and the offset from [Alignment.align], the same way an `Image` lays out its
 * bitmap. The rectangle may run past [available], as it does for [ContentScale.Crop], and the surface clips what
 * runs over.
 *
 * A side of [available] that is infinite is measured as [ContentScale.Fit] would and the rectangle starts at the
 * origin, since nothing else has a finite answer there.
 *
 * @param source The pixel size of the frame being shown, such as [VideoSurfaceState.outputSize].
 * @param available The space the surface was given.
 * @param contentScale How the frame fills that space.
 * @param alignment Where the frame sits inside that space when it does not fill it exactly.
 * @param layoutDirection The direction [alignment] reads start and end in.
 * @return The rectangle the frame is drawn into, empty when [available] is, and all of [available] while [source]
 * has no size yet.
 */
public fun videoContentRect(
  source: Size,
  available: ComposeSize,
  contentScale: ContentScale,
  alignment: Alignment,
  layoutDirection: LayoutDirection,
): Rect {
  if (available.width <= 0f || available.height <= 0f) return Rect.Zero
  if (source.width <= 0 || source.height <= 0) return Rect(Offset.Zero, available)

  val frame = ComposeSize(source.width.toFloat(), source.height.toFloat())
  val size =
    frame.scaledInto(available, contentScale).takeIf { it.isFinite() }
      ?: frame.scaledInto(available, ContentScale.Fit).takeIf { it.isFinite() }
      ?: frame
  if (!available.isFinite()) return Rect(Offset.Zero, size)

  val offset =
    alignment.align(
      IntSize(size.width.roundToInt(), size.height.roundToInt()),
      IntSize(available.width.roundToInt(), available.height.roundToInt()),
      layoutDirection,
    )
  return Rect(Offset(offset.x.toFloat(), offset.y.toFloat()), size)
}

private fun ComposeSize.scaledInto(
  available: ComposeSize,
  contentScale: ContentScale,
): ComposeSize {
  val factor = contentScale.computeScaleFactor(this, available)
  return ComposeSize(width * factor.scaleX, height * factor.scaleY)
}

private fun ComposeSize.isFinite(): Boolean = width.isFinite() && height.isFinite()
