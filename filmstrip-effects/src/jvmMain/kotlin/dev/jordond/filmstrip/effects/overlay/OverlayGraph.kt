package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.AuxInput
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.StillRepeat
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.animated.AnimatedCopies
import dev.jordond.filmstrip.picture.pictureColor

internal fun filterGraphOverlay(
  spec: ImageOverlay,
  attributes: Attributes,
  decoder: OverlayPictureDecoder?,
  read: HeldBytes = spec.image.encodedRead(),
  ceiling: Long = PICTURE_PEAK_CEILING,
  frameLimit: Long = FFMPEG_FRAME_LIMIT,
  atlases: LoweringShare<HdrTransfer?, AnimatedGraph> = LoweringShare(),
): EffectResolution {
  read.refusal?.let { return spec.refused(it) }
  val bytes = read.bytes
  val drawnOn = attributes.inputSize
  val drawnRange = spec.drawnRangeWithin(attributes.span)
  spec.sheetRefusal(attributes, drawnRange)?.let { return spec.refused(it) }
  spec.animationRefusal(attributes, drawnRange)?.let { return spec.refused(it) }
  if (bytes != null) {
    val held =
      when {
        attributes.hdrTransfer != null -> AnimatedCopies.FfmpegHdr
        pictureColor(bytes) != null -> AnimatedCopies.FfmpegTagged
        else -> AnimatedCopies.Ffmpeg
      }
    when (val animated = animatedRead(bytes, held, sheet = spec.sheet != null, ceiling = ceiling)) {
      AnimatedFlipbookRead.Still -> Unit
      is AnimatedFlipbookRead.Refused -> return spec.refused(animated.message)
      is AnimatedFlipbookRead.Drawn -> return spec.animatedOverlay(
        animated,
        attributes,
        decoder,
        atlases,
        ceiling,
        frameLimit,
      )
    }
  }
  val transfer = attributes.hdrTransfer
  if (transfer != null) {
    val picture =
      when (val read = storedPicture(spec.image, decoder, bytes)) {
        is StoredRead.Read -> read.picture
        is StoredRead.Undecoded -> return spec.refused(UNREADABLE_HDR_IMAGE.saying(read.reason))
        is StoredRead.Expired -> return EffectResolution.Failed(read.timedOut)
        is StoredRead.Undrawn -> return spec.refused(read.reason)
        StoredRead.Unread -> return spec.refused(UNREADABLE_HDR_IMAGE)
        StoredRead.Unseen -> return spec.refused(UNSEEN_COLOR)
      }
    val graded = hdrOverlayRaster(picture, transfer)
    val cells = spec.cellsOf(graded.size, HDR_TEXEL_BYTES, ceiling, frameLimit)
    if (cells is Cells.Refused) return spec.refused(cells.message)
    val placement = spec.placedOn(drawnOn, cells.drawnSize(graded.size))
    return PlacedPicture(
      spec,
      GraphPicture.Graded(graded, transfer),
      placement,
      spec.opacity,
      picture.limits,
      cells.flipbook(),
    ).lowered(attributes)
  }
  val drawn =
    when (val read = sdrOverlayImage(spec.image, decoder, bytes)) {
      is SdrOverlayImage.Drawn -> read
      is SdrOverlayImage.Refused -> return spec.refused(read.message)
      is SdrOverlayImage.Expired -> return EffectResolution.Failed(read.timedOut)
    }
  val shown = drawn.size ?: drawn.image.shownSize { return spec.refused(it) }
  val cells = spec.cellsOf(shown, SDR_TEXEL_BYTES, ceiling, frameLimit)
  if (cells is Cells.Refused) return spec.refused(cells.message)
  val placement = spec.placedOn(drawnOn, cells.drawnSize(shown))
  val opened = GraphPicture.Opened(drawn.image, drawn.orientation)
  return PlacedPicture(spec, opened, placement, spec.opacity, drawn.limits, cells.flipbook()).lowered(attributes)
}

private fun ImageOverlay.animatedOverlay(
  read: AnimatedFlipbookRead.Drawn,
  attributes: Attributes,
  decoder: OverlayPictureDecoder?,
  atlases: LoweringShare<HdrTransfer?, AnimatedGraph>,
  ceiling: Long,
  frameLimit: Long,
): EffectResolution {
  flipbookRefusal(attributes, ANIMATED_NO_GRID)?.let { return refused(it) }
  if (drawnRangeWithin(attributes.span).endExclusive == null || attributes.span.endExclusive == null) {
    return refused(ANIMATED_NO_END)
  }
  val transfer = attributes.hdrTransfer
  val bytesPerTexel = if (transfer == null) SDR_TEXEL_BYTES else HDR_TEXEL_BYTES
  val atlas = read.grid.size
  if (!sheetWithinFrameLimit(atlas, frameLimit)) return refused(animatedPastFrameLimit(atlas))
  if (!sheetFits(atlas, bytesPerTexel, ceiling)) return refused(animatedAtlasTooLarge(atlas, bytesPerTexel, ceiling))
  val built = atlases.valueFor(image, transfer) { animatedGraph(read, decoder, transfer) }
  val ready =
    when (built) {
      is AnimatedGraph.Ready -> built
      is AnimatedGraph.Refused -> return refused(built.message)
      is AnimatedGraph.Failed -> return EffectResolution.Failed(built.timedOut)
    }
  val placement = placedOn(attributes.inputSize, read.flipbook.cell)
  return PlacedPicture(this, ready.picture, placement, opacity, ready.limits, read.flipbook).lowered(attributes)
}

private sealed interface Cells {
  object Whole : Cells

  class Sheet(
    val flipbook: Flipbook,
  ) : Cells

  class Refused(
    val message: String,
  ) : Cells
}

private fun ImageOverlay.cellsOf(
  shown: Size,
  bytesPerTexel: Int,
  ceiling: Long,
  frameLimit: Long,
): Cells {
  val sheet = sheet ?: return Cells.Whole
  if (!sheetWithinFrameLimit(shown, frameLimit)) return Cells.Refused(sheetPastFrameLimit(shown))
  if (!sheetFits(shown, bytesPerTexel, ceiling)) {
    return Cells.Refused(sheetTooLargeToDraw(shown, bytesPerTexel, ceiling))
  }
  return when (val read = sheet.flipbookOver(shown)) {
    is FlipbookRead.Refused -> Cells.Refused(read.message)
    is FlipbookRead.Still -> Cells.Sheet(Flipbook(sheet.timeline, read.cell.size, listOf(read.cell)))
    is FlipbookRead.Drawn -> Cells.Sheet(read.flipbook)
  }
}

private fun Cells.drawnSize(shown: Size): Size = if (this is Cells.Sheet) flipbook.cell else shown

private fun Cells.flipbook(): Flipbook? = (this as? Cells.Sheet)?.flipbook

internal fun PlacedPicture.lowered(attributes: Attributes): EffectResolution {
  val drawnRange = effect.drawnRangeWithin(attributes.span)
  val still = drawnRect(placement, attributes.inputSize)
  val frames =
    when (val sampling = sampledFrames(attributes, drawnRange)) {
      Sampling.Still -> null
      is Sampling.Refused -> return EffectResolution.Unsupported(effect.id, sampling.message)
      is Sampling.Sampled -> sampling.frames
    }
  val fragment =
    when (val picture = picture) {
      is GraphPicture.Graded -> gradedOverlay(attributes, drawnRange, picture, frames, still)
      is GraphPicture.Opened -> openedOverlay(attributes, drawnRange, picture, frames, still)
    }
  return if (limits.isEmpty()) {
    EffectResolution.Resolved(PlatformEffect(fragment))
  } else {
    EffectResolution.Degraded(PlatformEffect(fragment), limits)
  }
}

private fun PlacedPicture.openedOverlay(
  attributes: Attributes,
  drawnRange: TimeRange,
  picture: GraphPicture.Opened,
  frames: List<SampledFrame>?,
  still: PixelRect,
): FilterFragment {
  val rate = attributes.frameRate
  val animated = frames?.takeIf { rate != null }
  val x = animated?.runsOf { it.drawn.x.toString() } ?: heldAt(still.x)
  val y = animated?.runsOf { it.drawn.y.toString() } ?: heldAt(still.y)
  val width = animated?.runsOf { it.drawn.width.toString() } ?: heldAt(still.width)
  val height = animated?.runsOf { it.drawn.height.toString() } ?: heldAt(still.height)
  val sized = !width.held || !height.held
  val opacity =
    if (animated == null || rate == null) {
      stillOpacityNodes(opacity)
    } else {
      opacityNodes(animated, rate, SDR_PLANES)
    }
  val fadesFirst = sized && opacity.any { it.name == "geq" }
  val prepare =
    buildList {
      addAll(orientationNodes(picture.orientation))
      if (flipbook != null && rate != null) addAll(cellNodes(flipbook, animated, rate, attributes.span, SDR_RGBA))
      if (sized) add(FilterNode("format", "pix_fmts" to SDR_RGBA))
      if (fadesFirst) addAll(opacity)
      add(scaleNode(width, height, rate))
      add(FilterNode("format", "pix_fmts" to SDR_RGBA))
      if (!fadesFirst) addAll(opacity)
      windowGate(drawnRange, attributes.span, rate)?.let { add(it) }
      if (sized) add(FilterNode("scale", PER_FRAME_SIZE))
    }

  val merge =
    buildList {
      add(FilterArgument("x", x.on(mergeClockOf(rate))))
      add(FilterArgument("y", y.on(mergeClockOf(rate))))
      add(FilterArgument("eof_action", "pass"))
      if (!x.held || !y.held) add(FilterArgument("eval", "frame"))
    }

  return FilterFragment(
    auxInputs = listOf(AuxInput(picture.image, prepare, attributes.auxTimeline(), repeatOf(flipbook))),
    merge = FilterNode("overlay", merge),
  )
}

internal fun repeatOf(flipbook: Flipbook?): StillRepeat =
  if (flipbook ==
    null
  ) {
    StillRepeat.Demuxer
  } else {
    StillRepeat.Graph
  }

private fun mergeClockOf(rate: FrameRate?): String = rate?.let(::mergeFrameClock).orEmpty()

/**
 * The filters that lay a picture out the way [orientation] shows it, in the order they run.
 *
 * It is empty for [PictureOrientation.Normal].
 */
@InternalFilmstripApi
public fun orientationNodes(orientation: PictureOrientation): List<FilterNode> =
  when (orientation) {
    PictureOrientation.Normal -> emptyList()
    PictureOrientation.FlipHorizontal -> listOf(FilterNode("hflip"))
    PictureOrientation.Rotate180 -> listOf(FilterNode("hflip"), FilterNode("vflip"))
    PictureOrientation.FlipVertical -> listOf(FilterNode("vflip"))
    PictureOrientation.Transpose -> listOf(FilterNode("transpose", "dir" to "cclock_flip"))
    PictureOrientation.Rotate90 -> listOf(FilterNode("transpose", "dir" to "clock"))
    PictureOrientation.Transverse -> listOf(FilterNode("transpose", "dir" to "clock_flip"))
    PictureOrientation.Rotate270 -> listOf(FilterNode("transpose", "dir" to "cclock"))
  }

private fun ImageOverlay.refused(message: String): EffectResolution = EffectResolution.Unsupported(id, message)

private val PER_FRAME_SIZE =
  listOf(FilterArgument("w", "iw"), FilterArgument("h", "ih"), FilterArgument("eval", "frame"))

private const val SDR_RGBA = "rgba"

private const val SDR_TEXEL_BYTES = 4
private const val HDR_TEXEL_BYTES = 8
private val SDR_PLANES = OpacityPlanes("gbrap", SDR_RGBA)

private const val UNREADABLE_HDR_IMAGE =
  "The overlay image could not be read. On an HDR grade this backend decodes the picture to carry " +
    "its colors onto the grade's signal, and it could not decode it, so the same picture fails on an " +
    "SDR grade too. Check that the path or URL is readable by this process, and that the bytes are a " +
    "picture this ffmpeg build decodes."
