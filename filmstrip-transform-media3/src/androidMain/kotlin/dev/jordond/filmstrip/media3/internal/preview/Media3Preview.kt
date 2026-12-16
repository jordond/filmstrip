package dev.jordond.filmstrip.media3.internal.preview

import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItemSequence
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media3.internal.ClipPace
import dev.jordond.filmstrip.media3.internal.EffectWrapper
import dev.jordond.filmstrip.media3.internal.HiddenFrames
import dev.jordond.filmstrip.media3.internal.LiveSlot
import dev.jordond.filmstrip.media3.internal.SINGLE_INPUT_HIDDEN_FRAMES
import dev.jordond.filmstrip.media3.internal.SlotPace
import dev.jordond.filmstrip.media3.internal.SlotPin
import dev.jordond.filmstrip.media3.internal.SlotSwap
import dev.jordond.filmstrip.media3.internal.UNIT_SPEED_STEPS
import dev.jordond.filmstrip.media3.internal.UnwrappedEffects
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.isGap
import dev.jordond.filmstrip.media3.internal.kernelProcessors
import dev.jordond.filmstrip.media3.internal.liveGainProcessors
import dev.jordond.filmstrip.media3.internal.liveSlotFor
import dev.jordond.filmstrip.media3.internal.route.FIRST_LANE
import dev.jordond.filmstrip.media3.internal.route.LaneCapture
import dev.jordond.filmstrip.media3.internal.route.LaneCompositorSettings
import dev.jordond.filmstrip.media3.internal.route.LaneDrawMode
import dev.jordond.filmstrip.media3.internal.route.LaneMix
import dev.jordond.filmstrip.media3.internal.route.LanePicture
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.SECOND_LANE
import dev.jordond.filmstrip.media3.internal.route.drawsAt
import dev.jordond.filmstrip.media3.internal.slotRepeatToleranceUs
import dev.jordond.filmstrip.media3.internal.toMedia3
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.drawsSameFormatAs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

/**
 * A lowered composition a preview can keep hold of while it plays.
 *
 * The graph is the one an export of the same edit would run, built through the same lowering, with
 * every position a parameter can reach kept behind a slot that can be swapped. That is what lets a
 * brightness slider or a crop drag change the picture without media3 reconfiguring the whole
 * pipeline, which `CompositionPlayer.setComposition` does on every call.
 *
 * @property composition What the player is handed.
 * @property spans Where each clip of the video sequences sits, for reading a frame back.
 */
@InternalFilmstripApi
public class Media3Preview internal constructor(
  public val composition: Composition,
  public val spans: List<Media3Span>,
  private val slots: List<LiveSlot>,
  resolved: ResolvedComposition,
  private var bounds: Media3ClipReads,
  private val slotPin: SlotPin,
  internal val hidden: HiddenFrames,
  private val route: Media3Route,
) {
  /**
   * The plan the standing graph draws, which a swap replaces.
   */
  public var resolved: ResolvedComposition = resolved
    private set

  /**
   * The composition-level chain, which a frame reader runs after a span's own.
   */
  public val compositionEffects: List<Effect> get() = composition.effects.videoEffects

  /**
   * How many of the composition's sequences carry video.
   *
   * More than one is only ever laid for the two input route.
   */
  public val videoSequences: Int = composition.sequences.count { it.carriesVideo }

  /**
   * The clip on screen at [position], the one on the first lane inside a transition, or null where the timeline has a
   * gap.
   */
  public fun spanAt(position: Duration): Media3Span? = spans.firstOrNull { it.covers(position) }

  /**
   * The slot the sample shown at [position] is written on, which is [position] itself where the slot is the first that
   * shows its sample or where the timeline has nothing held there.
   *
   * media3 drops every decoded frame before a seek's position, so a paused seek into a later slot of a held sample has
   * to go to this slot for the sample to be decoded at all. Inside a transition that is the earlier of the two clips'
   * slots, since both lanes decode from it.
   */
  public fun firstSlotOf(position: Duration): Duration =
    spans.filter { it.covers(position) }.minOfOrNull { it.firstSlotOf(position) } ?: position

  private fun Media3Span.firstSlotOf(position: Duration): Duration {
    if (shown.isEmpty()) return position
    val rate = resolved.output.frameRate
    val offset = position - start + (rate.period / SLOT_SHARE)
    val found = shown.binarySearch { (written, _) -> written.compareTo(offset) }
    val index = if (found >= 0) found else (-found - 2).coerceAtLeast(0)
    return minOf(position, start + shown[index].first)
  }

  /**
   * The composition times of the frames the blur at [position] is measured from that a seek resting there has to draw
   * ahead of it, earliest first.
   *
   * Empty when nothing there blurs, or when the graph already holds those frames. On the single input route it is the
   * one frame shown before the slot.
   */
  public fun shutterReferencesOf(position: Duration): List<Duration> =
    spans
      .filter { it.covers(position) }
      .mapNotNull { it.seekReferenceOf(position) }
      .distinct()
      .sorted()

  /**
   * Keeps the frames the graph is fed from [from] up to the one written at [until] off the screen. A seek to [from]
   * shows the frame at [until] first.
   *
   * The graph lets one such frame through before it stalls. Where more are fed, as on a clip sped up past one frame a
   * slot, [reseek] is called once the frame at [from] is kept, and seeking to [until] from there draws it.
   *
   * @return whether more than one frame is fed, so the seek to [from] waits on [reseek].
   */
  public fun hideFrames(
    from: Duration,
    until: Duration,
    reseek: () -> Unit,
  ): Boolean {
    val toleranceUs = slotRepeatToleranceUs(resolved.output.frameRate)
    val rangeUs = from.inWholeMicroseconds - toleranceUs..<until.inWholeMicroseconds - toleranceUs
    val splits = spans.sumOf { it.framesFedIn(rangeUs) } > SINGLE_INPUT_HIDDEN_FRAMES
    hidden.hide(rangeUs, reseek.takeIf { splits })
    return splits
  }

  /**
   * Lets every frame the graph draws reach the screen again, after [hideFrames].
   */
  public fun showFrames() {
    hidden.hide(LongRange.EMPTY)
  }

  /**
   * Hears whether the player plays.
   *
   * Only while it does may a frame with no earlier one to measure its motion from wait for the frame after it.
   */
  public fun playing(isPlaying: Boolean) {
    hidden.playing = isPlaying
  }

  /**
   * Whether the frame drawn at [presentationTimeUs] on the composition's clock stays off the screen until the one after
   * it is drawn.
   *
   * A frame waits when the player dropped every earlier one its blur could be measured from.
   */
  public fun waitsForNext(presentationTimeUs: Long): Boolean = hidden.waits(presentationTimeUs)

  /**
   * Hears that frames of the stream numbered [stream] are about to be drawn, so a slot repeat lets go of the frames of
   * the stream before it only through the flush that ends that stream.
   *
   * The number is the discontinuity number media3 stamps on each frame of a stream.
   */
  public fun streamQueued(stream: Int) {
    slotPin.stream = stream
  }

  /**
   * Holds the slot [position] lands on while the player rests there, or lets go where that slot is the first its sample
   * is written on or [position] is null.
   *
   * A held slot is drawn at its own time whatever replays the frame, so a redraw of a paused repeat draws the repeat.
   */
  public fun pinSlot(position: Duration?) {
    if (position == null) showFrames()
    slotPin.dropsAhead = false
    slotPin.atUs =
      position
        ?.let { outputSlotTime(outputSlotOf(it, resolved.output.frameRate), resolved.output.frameRate) }
        ?.takeIf { firstSlotOf(it) != it }
        ?.inWholeMicroseconds
  }

  /**
   * Holds the slot [position] lands on while the player rests there, the first slot of a held sample included, or lets
   * go where [position] is null.
   *
   * A frame drawn while the slot is held hands on that slot alone, so a paused seek to the first slot of a held sample
   * draws that slot and none of the later ones, and a frame decoded ahead of the slot is not drawn at all.
   */
  public fun holdSlot(position: Duration?) {
    slotPin.dropsAhead = position != null
    slotPin.atUs =
      position
        ?.let { outputSlotTime(outputSlotOf(it, resolved.output.frameRate), resolved.output.frameRate) }
        ?.inWholeMicroseconds
  }

  /**
   * What a frame reader runs to draw [position], lowered fresh for this request.
   *
   * Not the chain the player is drawing with. That one is held behind slots which are
   * swapped in place and keep their identity, which is what lets a parameter reach a standing graph
   * without rebuilding it. A reader builds a graph of its own per request, so it takes a value.
   *
   * The item carries [revision] as its media id. Frame extraction runs on one player shared across
   * the process, and it only re-prepares that player when the media item differs, so two requests
   * for the same clip at the same time look identical to it however the effects changed in between.
   * A seek that resolves to the position it is already on renders nothing and repeats the frame it
   * last produced, which is the one drawn with the old chain. The revision is what one rendered
   * frame is decided by, so stamping it here makes the items differ exactly when the frame should
   * and stay equal when repeating the last one is the right answer.
   *
   * @param position The composition time to draw.
   * @param revision What this edit's frames are decided by, from `effectsRevision`.
   * @return the request, or null where the timeline draws nothing at [position].
   */
  public fun readbackAt(
    position: Duration,
    revision: Long,
  ): Media3Readback? = readbacksAt(listOf(position), revision)?.single()

  /**
   * What a frame reader runs to draw each of [positions], off one lowering.
   *
   * The clip layout is settled once for the whole run rather than once per position, and positions
   * landing on the same clip are handed the same [Media3Readback]. A reader compares those by
   * identity to see which of its positions one decoder can serve in a row.
   *
   * Everything [readbackAt] documents about the chain and the stamped media id holds here, since
   * that call is this one over a single position.
   *
   * A position inside a gap is handed the transparent still the export lays there, under the
   * composition's chain, so it draws the fill with the composition's effects and overlays over it.
   *
   * A position inside a transition between two clips is handed the clip on the first lane with the other first in
   * its [Media3Readback.mixedIn]. A layer drawn at the position follows there, in paint order. Each is drawn through
   * its own chain first, and the clip's chain mixes them in the way the compositor does before the composition's chain
   * runs.
   *
   * @param positions The composition times to draw.
   * @param revision What this edit's frames are decided by, from `effectsRevision`.
   * @return one request per entry in [positions], or null where the timeline draws nothing at all.
   */
  @Suppress("SwallowedException")
  public fun readbacksAt(
    positions: List<Duration>,
    revision: Long,
  ): List<Media3Readback>? {
    val fresh =
      try {
        resolved.toMedia3(
          UnwrappedEffects,
          bounds,
          ownsAudioSpeed = false,
          exactLengths = false,
          drawsFrames = true,
          route = route,
        )
      } catch (refused: Media3LoweringFailure) {
        return null
      }

    val laid = fresh.videoSpans(withGaps = true)
    if (laid.isEmpty()) return null

    val compositionEffects = fresh.effects.videoEffects
    val lanes = fresh.videoCompositorSettings as? LaneCompositorSettings
    val stamped =
      laid.map { span ->
        Media3Span(
          start = span.start,
          end = span.end,
          item =
            span.item
              .buildUpon()
              .setMediaId(revision.toString())
              .build(),
          effects = span.effects,
          still = span.still,
          shown = span.shown,
          speed = span.speed,
          lane = span.lane,
        )
      }

    val rate = resolved.output.frameRate
    val first = lanes?.sequenceOf(0, FIRST_LANE) ?: FIRST_LANE
    val second = lanes?.sequenceOf(0, SECOND_LANE)
    val primarySpans = if (lanes == null) stamped else stamped.filter { it.lane == first || it.lane == second }
    return positions.map { position ->
      val slot = outputSlotOf(position, rate)
      val draw = lanes?.drawAt(slot, 1, 1)

      fun onSequence(sequence: Int?): Media3Span? = stamped.firstOrNull { it.lane == sequence && it.covers(position) }
      val upper = onSequence(first)
      val lower = onSequence(second)
      val layers =
        lanes?.layers?.drawsAt(slot, lanes.transfer).orEmpty().mapNotNull { layer ->
          layerReadbackOf(layer, lanes?.transfer, position, rate, ::onSequence)
        }
      val layerMixes = layers.map { it.mix }
      if (lanes != null && draw?.mode != LaneDrawMode.Show && upper != null && lower != null) {
        val picture = LanePicture()
        val partner =
          Media3Readback(
            lower,
            lower.readbackChain(listOf(LaneCapture(picture)), lower.restampOf(position, rate)),
            emptyList(),
          )
        val mixed =
          listOf(LaneMix(picture) { width, height -> lanes.drawAt(slot, width, height) }) + layerMixes +
            compositionEffects
        Media3Readback(
          upper,
          upper.readbackChain(mixed, upper.restampOf(position, rate)),
          listOf(partner) + layers.flatMap { it.pictures },
        )
      } else {
        val span =
          (if (draw?.shownLane == SECOND_LANE) lower else upper)
            ?: stamped.firstOrNull { it.lane == first && it.covers(position) }
            ?: primarySpans.firstOrNull { it.covers(position) }
            ?: primarySpans.last()
        Media3Readback(
          span,
          span.readbackChain(layerMixes + compositionEffects, span.restampOf(position, rate)),
          layers.flatMap { it.pictures },
        )
      }
    }
  }

  /**
   * Swaps in the effect parameters [next] carries, for every frame drawn from here on.
   *
   * The plan is lowered again and matched position for position against the standing chain. A
   * color or geometry matrix is re-read by media3 on every draw, so those positions take the new
   * value. Anything else, an overlay or a fill pass, is fixed for the life of the graph and only
   * matches an identical re-lowering. A layer's opacity is read by the compositor on every frame, so it swaps
   * too while the layer keeps its rect and slots. A stream's audio effects are swapped in at the next block it plays,
   * and so is a clip's level, its fades with it.
   *
   * @param bounds The samples [next]'s clips decode, which frames read from here on are laid by.
   * @return true when the standing graph now draws [next], false when it has to be rebuilt.
   */
  @Suppress("SwallowedException")
  public fun updateParameters(
    next: ResolvedComposition,
    bounds: Media3ClipReads,
  ): Boolean {
    if (!resolved.drawsSameFormatAs(next)) return false
    if (next.path != resolved.path) return false

    val incoming = mutableListOf<Effect>()
    val lowered =
      try {
        next.toMedia3(
          EffectWrapper { effect -> effect.also(incoming::add) },
          bounds,
          ownsAudioSpeed = false,
          exactLengths = false,
          liveGain = true,
          writesEverySlot = true,
          slotPin = slotPin,
          hidden = hidden,
          drawsFrames = true,
          route = route,
        )
      } catch (refused: Media3LoweringFailure) {
        return false
      }

    if (incoming.size != slots.size) return false
    val swaps = slots.indices.map { slots[it].swapTo(incoming[it]) ?: return false }
    val standingLanes = composition.videoCompositorSettings as? LaneCompositorSettings
    val layerSwap =
      standingLanes?.let { it.layerSwapTo(lowered.videoCompositorSettings as? LaneCompositorSettings) ?: return false }
    if (standingLanes == null && lowered.videoCompositorSettings is LaneCompositorSettings) return false
    val kernels = composition.kernelProcessors()
    val incomingKernels = lowered.kernelProcessors()
    if (kernels.keys != incomingKernels.keys) return false
    if (kernels.any { (stream, standing) -> standing.start != incomingKernels.getValue(stream).start }) return false
    val gains = composition.liveGainProcessors()
    val incomingGains = lowered.liveGainProcessors()
    if (gains.keys != incomingGains.keys) return false
    swaps.forEach(SlotSwap::install)
    layerSwap?.invoke()
    kernels.forEach { (stream, standing) -> standing.swap(incomingKernels.getValue(stream).effects) }
    gains.forEach { (stream, standing) -> standing.swap(incomingGains.getValue(stream).gain) }
    resolved = next
    this.bounds = bounds
    return true
  }
}

/**
 * Lowers this plan for a preview, keeping hold of every position a parameter change can reach.
 *
 * @param bounds The samples each clip decodes, read off its container by `readClips`, the same ones an export of
 * this plan lays its items by.
 * @param route The route the preview draws through, which places the fill and the signal pass the way an export on
 * that route does.
 * @throws Media3LoweringFailure when a source cannot be lowered.
 */
@InternalFilmstripApi
public fun ResolvedComposition.toMedia3Preview(
  bounds: Media3ClipReads,
  route: Media3Route,
): Media3Preview {
  val slots = mutableListOf<LiveSlot>()
  val slotPin = SlotPin()
  val hidden = HiddenFrames()
  val composition =
    toMedia3(
      EffectWrapper { effect -> liveSlotFor(effect).also(slots::add).effect },
      bounds,
      ownsAudioSpeed = false,
      exactLengths = false,
      liveGain = true,
      writesEverySlot = true,
      slotPin = slotPin,
      hidden = hidden,
      drawsFrames = true,
      route = route,
    )
  return Media3Preview(composition, composition.videoSpans(), slots, this, bounds, slotPin, hidden, route)
}

private fun Composition.videoSpans(withGaps: Boolean = false): List<Media3Span> =
  sequences.filter { it.carriesVideo }.flatMapIndexed { lane, sequence -> sequence.videoSpans(lane, withGaps) }

private fun EditedMediaItemSequence.videoSpans(
  lane: Int,
  withGaps: Boolean,
): List<Media3Span> {
  var at = 0L
  return editedMediaItems.mapNotNull { item ->
    val start = at
    at += item.presentationDurationUs
    val local = item.mediaItem.localConfiguration
    if (local == null || (item.isGap && !withGaps)) {
      null
    } else {
      Media3Span(
        start = start.microseconds,
        end = at.microseconds,
        item = item.mediaItem,
        effects = item.effects.videoEffects,
        still = local.imageDurationMs != C.TIME_UNSET,
        shown = (item.speedProvider as? SlotPace)?.shown.orEmpty(),
        speed = (item.speedProvider as? ClipPace)?.steps ?: UNIT_SPEED_STEPS,
        lane = lane,
      )
    }
  }
}

private val EditedMediaItemSequence.carriesVideo: Boolean get() = C.TRACK_TYPE_VIDEO in trackTypes

private const val SLOT_SHARE = 4
