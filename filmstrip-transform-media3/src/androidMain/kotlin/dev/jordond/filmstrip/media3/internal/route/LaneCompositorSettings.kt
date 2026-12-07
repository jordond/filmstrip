@file:OptIn(ExperimentalFilmstripApi::class)

package dev.jordond.filmstrip.media3.internal.route

import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.Size
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import kotlin.time.Duration.Companion.microseconds

/**
 * The video sequence a clip is laid on outside a transition, and the upper of the two inside one.
 */
@InternalFilmstripApi
public const val UPPER_LANE: Int = 0

internal const val LOWER_LANE = 1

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
  val shownLane: Int = UPPER_LANE,
  val incomingLane: Int = UPPER_LANE,
  val progress: Double = 0.0,
  val geometry: LaneGeometry? = null,
  val transfer: HdrTransfer? = null,
)

internal class LaneCompositorSettings(
  val windows: List<LaneWindow>,
  private val lowerLaneSlots: List<LongRange>,
  private val frameRate: FrameRate,
  val transfer: HdrTransfer?,
) : VideoCompositorSettings {
  fun slotOf(presentationTimeUs: Long): Long = outputSlotOf(presentationTimeUs.microseconds, frameRate)

  fun drawAt(
    slot: Long,
    width: Int,
    height: Int,
  ): LaneDraw {
    val window = windows.firstOrNull { slot in it.overlap }
    if (window == null) {
      return LaneDraw(LaneDrawMode.Show, shownLane = if (lowerLaneSlots.any { slot in it }) LOWER_LANE else UPPER_LANE)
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

  override fun getOutputSize(inputSizes: List<Size>): Size = inputSizes[UPPER_LANE]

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

internal val ResolvedComposition.pictureTrack: ResolvedTrack?
  get() = tracks.firstOrNull { it.content != TrackContent.Audio && it.clips.isNotEmpty() }

/**
 * Whether this plan lays a clip on the lower lane, so a frame inside a transition mixes two clips.
 */
@InternalFilmstripApi
public val ResolvedComposition.mixesTwoClips: Boolean
  get() = laneCompositorSettings() != null

internal fun ResolvedComposition.laneCompositorSettings(): LaneCompositorSettings? {
  val track = pictureTrack ?: return null
  val rate = output.frameRate
  val laid = track.clips.filter { !outputSlotsOf(it.span, rate).isEmpty() }
  if (laid.none { it.lane == LOWER_LANE }) return null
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
  val lower = laid.filter { it.lane == LOWER_LANE }.map { outputSlotsOf(it.span, rate) }
  return LaneCompositorSettings(windows, lower, rate, hdrTransfer)
}
