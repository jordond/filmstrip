package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.AuxInput
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterCrop
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effect.exactCrop
import dev.jordond.filmstrip.effects.ALPHA_TO_RGB
import dev.jordond.filmstrip.effects.GRADE_WITH_ALPHA_TO_FLOAT
import dev.jordond.filmstrip.effects.HDR_RGBA
import dev.jordond.filmstrip.effects.HdrGradeTables
import dev.jordond.filmstrip.effects.PIXEL
import dev.jordond.filmstrip.effects.RGBA_TO_FLOAT
import dev.jordond.filmstrip.effects.displayLightFromSignal
import dev.jordond.filmstrip.effects.geq
import dev.jordond.filmstrip.effects.keepingAlpha
import dev.jordond.filmstrip.effects.shifted
import dev.jordond.filmstrip.effects.shiftedSignalToGrade
import dev.jordond.filmstrip.effects.signalFromDisplayLight
import dev.jordond.filmstrip.effects.signalFromGrade
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource

internal fun PlacedPicture.gradedOverlay(
  attributes: Attributes,
  drawnRange: TimeRange,
  graded: GraphPicture.Graded,
  frames: List<SampledFrame>?,
  still: PixelRect,
): FilterFragment {
  val rate = attributes.frameRate
  val animated = frames?.takeIf { rate != null }
  val layout = hdrOverlayLayout(animated?.map { it.drawn } ?: listOf(still), attributes.inputSize)
  val window =
    HdrWindow(
      x = animated?.runsOf { layout.windowX(it.drawn.x).toString() } ?: heldAt(layout.windowX(still.x)),
      y = animated?.runsOf { layout.windowY(it.drawn.y).toString() } ?: heldAt(layout.windowY(still.y)),
      width = animated?.runsOf { it.drawn.width.toString() } ?: heldAt(still.width),
      height = animated?.runsOf { it.drawn.height.toString() } ?: heldAt(still.height),
    )
  val opacity =
    if (animated == null || rate == null) {
      stillOpacityNodes(opacity)
    } else {
      opacityNodes(animated, rate, HDR_PLANES)
    }
  val fading = opacity.any { it.name == "geq" }
  val gate = listOfNotNull(windowGate(drawnRange, attributes.span, rate))

  fun branch(
    mask: Boolean,
    moving: Boolean,
  ): AuxInput {
    val alpha = if (mask) opacity else emptyList()
    val fadesFirst = fading && window.sized
    return AuxInput(
      ImageSource.ofOwnedBytes(graded.raster.png),
      buildList {
        if (flipbook != null && rate != null) {
          addAll(cellNodes(flipbook, animated, rate, attributes.span, HDR_RGBA))
        }
        if (window.sized) add(FilterNode("format", "pix_fmts" to HDR_RGBA))
        if (fadesFirst) addAll(alpha)
        add(scaleNode(window.width, window.height, rate))
        if (!window.sized) add(FilterNode("format", "pix_fmts" to HDR_RGBA))
        if (!fadesFirst) addAll(alpha)
        if (mask) addAll(gate)
        addAll(layout.windowNodes(window, rate))
      },
      if (moving) attributes.auxTimeline() else null,
      repeatOf(flipbook),
    )
  }

  val moves = window.moves || flipbook != null
  val picture = branch(mask = false, moving = moves)
  val mask = branch(mask = true, moving = moves || fading || gate.isNotEmpty())

  return hdrOverlayFragment(graded.transfer, layout, picture, mask)
}

internal class HdrWindow(
  val x: FrameRuns,
  val y: FrameRuns,
  val width: FrameRuns,
  val height: FrameRuns,
) {
  val sized: Boolean get() = !width.held || !height.held

  val moves: Boolean get() = sized || !x.held || !y.held
}

internal fun HdrOverlayLayout.windowNodes(
  window: HdrWindow,
  rate: FrameRate?,
): List<FilterNode> =
  buildList {
    val padding =
      buildList {
        add(FilterArgument("w", canvas.width.toString()))
        add(FilterArgument("h", canvas.height.toString()))
        add(FilterArgument("x", left.toString()))
        add(FilterArgument("y", top.toString()))
        add(FilterArgument("color", TRANSPARENT))
        if (window.sized) add(FilterArgument("eval", "frame"))
      }
    add(FilterNode("pad", padding))
    val whole = canvas.width == region.width && canvas.height == region.height
    val atOrigin = listOf(window.x, window.y).all { it.held && it.runs.single().value == "0" }
    if (!whole || !atOrigin) {
      val clock = rate?.let(::branchFrameClock).orEmpty()
      add(
        exactCrop(region.width.toString(), region.height.toString(), window.x.on(clock), window.y.on(clock)),
      )
    }
  }

internal fun hdrOverlayFragment(
  transfer: HdrTransfer,
  layout: HdrOverlayLayout,
  picture: AuxInput,
  mask: AuxInput,
): FilterFragment {
  val region = layout.region
  val tables = mutableListOf<Sidecar>()
  val light = tables.displayLightFromSignal(transfer)
  val encode =
    geq(signalFromDisplayLight(transfer, STRAIGHT).mapIndexed { channel, signal -> shifted(signal, channel) })
      .keepingAlpha()

  return FilterFragment(
    crop =
      FilterCrop(
        width = region.width.toString(),
        height = region.height.toString(),
        x = region.x.toString(),
        y = region.y.toString(),
      ),
    chain = GRADE_WITH_ALPHA_TO_FLOAT + tables.signalFromGrade() + light + PREMULTIPLIED,
    auxInputs =
      listOf(
        AuxInput(picture.image, picture.chain + OPAQUE_TO_FLOAT + light, picture.timeline, picture.repeat),
        AuxInput(mask.image, mask.chain + ALPHA_TO_RGB + RGBA_TO_FLOAT, mask.timeline, mask.repeat),
      ),
    merge = FilterNode("maskedmerge"),
    post = listOf(encode) + tables.shiftedSignalToGrade(alpha = true),
    sidecars = tables.distinct(),
  )
}

private val OPAQUE_TO_FLOAT =
  listOf(FilterNode("format", "pix_fmts" to HDR_RGBA), FilterNode("lutrgb", "a" to "maxval")) +
    RGBA_TO_FLOAT.last()

private val PREMULTIPLIED = geq(PIXEL.map { "$it*alpha(X,Y)" }).keepingAlpha()
private val STRAIGHT = PIXEL.map { "if(gt(alpha(X,Y),0),$it/alpha(X,Y),$it)" }

private const val TRANSPARENT = "black@0"

private val HDR_PLANES = OpacityPlanes("gbrap16le", HDR_RGBA)
