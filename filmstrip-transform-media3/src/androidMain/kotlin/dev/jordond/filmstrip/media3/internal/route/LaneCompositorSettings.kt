@file:OptIn(ExperimentalFilmstripApi::class)

package dev.jordond.filmstrip.media3.internal.route

import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.Size
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.resolve.layerSlotsOf
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import kotlin.time.Duration.Companion.microseconds

/**
 * The lane a clip is laid on outside a transition, and one of the two lanes a transition mixes.
 *
 * The other is [SECOND_LANE]. Either lane can hold a transition's incoming clip.
 */
@InternalFilmstripApi
public const val FIRST_LANE: Int = 0

internal const val SECOND_LANE = 1

internal const val PRIMARY_SEQUENCE = 0

internal data class SequenceRole(
  val trackIndex: Int,
  val lane: Int,
)

internal const val EIGHT_BIT_CODES = 256

internal data class LaneWindow(
  val slots: LongRange,
  val overlap: LongRange,
  val easing: Easing,
  val kind: TransitionKind,
  val incomingLane: Int,
)

internal enum class LaneDrawMode { Show, Dissolve, Wipe, Slide, Push }

internal data class LaneGeometry(
  val vertical: Boolean,
  val reversed: Boolean,
  val extentPx: Int,
  val edgePx: Int,
)

internal data class LaneDraw(
  val mode: LaneDrawMode,
  val shownLane: Int = FIRST_LANE,
  val incomingLane: Int = FIRST_LANE,
  val progress: Double = 0.0,
  val geometry: LaneGeometry? = null,
  val transfer: HdrTransfer? = null,
)

internal class LaneCompositorSettings(
  val roles: List<SequenceRole>,
  val windows: List<LaneWindow>,
  layers: List<LaneLayer>,
  private val lowerLaneSlots: List<LongRange>,
  private val frameRate: FrameRate,
  val transfer: HdrTransfer?,
) : VideoCompositorSettings {
  @Volatile
  var layers: List<LaneLayer> = layers
    private set

  fun layerSwapTo(next: LaneCompositorSettings?): (() -> Unit)? {
    if (next == null || next.roles != roles || next.windows != windows || next.transfer != transfer) return null
    if (next.lowerLaneSlots != lowerLaneSlots || next.frameRate != frameRate) return null
    val incoming = next.layers
    if (incoming.map { it.sequence to it.slots } != layers.map { it.sequence to it.slots }) return null
    return { layers = incoming }
  }

  fun sequenceOf(
    trackIndex: Int,
    lane: Int,
  ): Int? = roles.indexOf(SequenceRole(trackIndex, lane)).takeIf { it >= 0 }

  fun slotOf(presentationTimeUs: Long): Long = outputSlotOf(presentationTimeUs.microseconds, frameRate)

  fun layerDrawsAt(presentationTimeUs: Long): List<LayerDraw> = layers.drawsAt(slotOf(presentationTimeUs))

  fun drawAt(
    slot: Long,
    width: Int,
    height: Int,
  ): LaneDraw {
    val window = windows.firstOrNull { slot in it.overlap }
    if (window == null) {
      return LaneDraw(LaneDrawMode.Show, shownLane = if (lowerLaneSlots.any { slot in it }) SECOND_LANE else FIRST_LANE)
    }
    val progress = transitionProgressAt(slot, window.slots, window.easing)
    val mode =
      when (window.kind) {
        TransitionKind.Dissolve, is TransitionKind.FadeThrough -> LaneDrawMode.Dissolve
        is TransitionKind.Wipe -> LaneDrawMode.Wipe
        is TransitionKind.Slide -> LaneDrawMode.Slide
        is TransitionKind.Push -> LaneDrawMode.Push
        else -> error("No lane draw mode for transition kind ${window.kind}.")
      }
    return LaneDraw(
      mode = mode,
      incomingLane = window.incomingLane,
      progress = progress,
      geometry = window.kind.geometryIn(progress, width, height),
      transfer = transfer,
    )
  }

  override fun getOutputSize(inputSizes: List<Size>): Size = inputSizes[PRIMARY_SEQUENCE]

  override fun getOverlaySettings(
    inputId: Int,
    presentationTimeUs: Long,
  ): OverlaySettings = object : OverlaySettings {}
}

internal fun VideoCompositorSettings?.laneDrawAt(
  presentationTimeUs: Long,
  width: Int,
  height: Int,
): LaneDraw =
  when (this) {
    is LaneCompositorSettings -> drawAt(slotOf(presentationTimeUs), width, height)
    else -> LaneDraw(LaneDrawMode.Show)
  }

internal fun VideoCompositorSettings?.primarySequenceOf(lane: Int): Int? =
  when (this) {
    is LaneCompositorSettings -> sequenceOf(0, lane)
    else -> PRIMARY_SEQUENCE.takeIf { lane == FIRST_LANE }
  }

internal fun dissolvedCodes(progress: Double): ByteArray =
  ByteArray(EIGHT_BIT_CODES * EIGHT_BIT_CODES) {
    dissolvedCode(it / EIGHT_BIT_CODES, it % EIGHT_BIT_CODES, progress).toByte()
  }

private fun TransitionKind.geometryIn(
  progress: Double,
  width: Int,
  height: Int,
): LaneGeometry? =
  when (this) {
    TransitionKind.Dissolve, is TransitionKind.FadeThrough -> null
    is TransitionKind.Wipe -> edged(from, width, height) { wipeEdgePx(progress, it) }
    is TransitionKind.Slide -> edged(from, width, height) { slideOffsetPx(progress, it) }
    is TransitionKind.Push -> edged(from, width, height) { slideOffsetPx(progress, it) }
    else -> error("No lane geometry for transition kind $this.")
  }

private inline fun edged(
  from: TransitionEdge,
  width: Int,
  height: Int,
  edgeAt: (extent: Int) -> Int,
): LaneGeometry {
  val vertical = from == TransitionEdge.Top || from == TransitionEdge.Bottom
  val reversed = from == TransitionEdge.End || from == TransitionEdge.Bottom
  val extent = if (vertical) height else width
  return LaneGeometry(vertical, reversed, extent, edgeAt(extent))
}

/**
 * Whether this plan draws two pictures from clips at once: a clip on the second lane, so a frame inside a transition
 * mixes two clips, or a layer laid over the primary track at any opacity.
 */
@InternalFilmstripApi
public val ResolvedComposition.drawsTwoPictures: Boolean
  get() = laneCompositorSettings() != null

internal val ResolvedComposition.layerIndices: List<Int>
  get() =
    tracks.indices.filter { index ->
      tracks[index].layer != null && tracks[index].layerSlotsOf(output.frameRate).isNotEmpty()
    }

internal val ResolvedComposition.primaryHeldTail: LongRange
  get() = if (layerIndices.isEmpty()) LongRange.EMPTY else heldTail

internal fun ResolvedComposition.laneCompositorSettings(): LaneCompositorSettings? {
  val track = tracks.first()
  val rate = output.frameRate
  val laid = track.clips.filter { !outputSlotsOf(it.span, rate).isEmpty() }
  val layers = layerIndices
  val laysSecond = laid.any { it.lane == SECOND_LANE }
  if (!laysSecond && layers.isEmpty()) return null
  val windows =
    track.clips.mapNotNull { clip ->
      val edge = clip.transitionIn ?: return@mapNotNull null
      val partner = edge.partner as? TransitionPartner.Clip ?: return@mapNotNull null
      val own = outputSlotsOf(clip.span, rate)
      val other = outputSlotsOf(track.clips[partner.index].span, rate)
      LaneWindow(
        edge.slots,
        maxOf(own.first, other.first)..minOf(own.last, other.last),
        edge.easing,
        edge.kind,
        clip.lane,
      )
    }
  val held = primaryHeldTail
  val second =
    laid.filter { it.lane == SECOND_LANE }.map { outputSlotsOf(it.span, rate) } +
      listOfNotNull(held.takeIf { !it.isEmpty() && track.clips.last().lane == SECOND_LANE })
  val roles =
    listOf(SequenceRole(0, FIRST_LANE)) +
      listOfNotNull(SequenceRole(0, SECOND_LANE).takeIf { laysSecond }) +
      layers.map { SequenceRole(it, FIRST_LANE) }
  val laneLayers =
    layers.map { index ->
      val layer = checkNotNull(tracks[index].layer)
      LaneLayer(
        sequence = roles.indexOf(SequenceRole(index, FIRST_LANE)),
        slots = tracks[index].layerSlotsOf(rate),
        scissor = layer.pixelRectIn(output.size),
        opacity = layer.opacity,
      )
    }
  return LaneCompositorSettings(roles, windows, laneLayers, second, rate, hdrTransfer)
}
