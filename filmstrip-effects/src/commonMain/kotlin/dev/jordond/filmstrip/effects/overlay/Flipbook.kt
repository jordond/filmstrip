package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.picture.FrameTimeline
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.animated.AtlasGrid
import kotlin.time.Duration

internal class Flipbook(
  val timeline: FrameTimeline,
  val cell: Size,
  val cells: List<PictureCrop>,
) {
  fun frameOnSlot(
    drawnStart: Duration,
    slot: Long,
    frameRate: FrameRate,
  ): Int = timeline.frameOnSlot(drawnStart, slot, frameRate)

  fun frameAt(
    drawnStart: Duration,
    compositionTime: Duration,
    frameRate: FrameRate,
  ): Int = timeline.frameAt(drawnStart, compositionTime, frameRate)

  fun cellOnSlot(
    drawnStart: Duration,
    slot: Long,
    frameRate: FrameRate,
  ): PictureCrop = cells[frameOnSlot(drawnStart, slot, frameRate)]

  fun cellAt(
    drawnStart: Duration,
    compositionTime: Duration,
    frameRate: FrameRate,
  ): PictureCrop = cells[frameAt(drawnStart, compositionTime, frameRate)]
}

internal fun AtlasGrid.flipbook(timeline: FrameTimeline): Flipbook = Flipbook(timeline, cell, cells)

internal sealed interface FlipbookRead {
  class Still(
    val cell: PictureCrop,
  ) : FlipbookRead

  class Drawn(
    val flipbook: Flipbook,
  ) : FlipbookRead

  class Refused(
    val message: String,
  ) : FlipbookRead
}

internal fun SpriteSheet.flipbookOver(shown: Size): FlipbookRead {
  if (shown.width <= 0 || shown.height <= 0 || shown.width % columns != 0 || shown.height % rows != 0) {
    return FlipbookRead.Refused(sheetNotDivisible(this, shown))
  }
  val cell = Size(shown.width / columns, shown.height / rows)
  val cells =
    List(frameCount) { index -> PictureCrop((index % columns) * cell.width, (index / columns) * cell.height, cell) }
  return if (frameCount == 1) {
    FlipbookRead.Still(cells[0])
  } else {
    FlipbookRead.Drawn(Flipbook(timeline, cell, cells))
  }
}

internal fun flipbookRefusal(
  attributes: Attributes,
  refusal: String = FLIPBOOK_NO_GRID,
): String? = if (attributes.frameRate == null) refusal else null

internal fun sheetNotDivisible(
  sheet: SpriteSheet,
  shown: Size,
): String =
  "A sprite sheet of ${sheet.columns} columns and ${sheet.rows} rows needs a picture whose width divides by " +
    "${sheet.columns} and whose height divides by ${sheet.rows}, and this one is shown at " +
    "${shown.width}x${shown.height}."

internal const val FLIPBOOK_NO_GRID =
  "A sprite sheet is drawn one cell per output frame, and this composition resolved no frame rate to count them " +
    "on. Give the export a frame rate."
