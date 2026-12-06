package dev.jordond.filmstrip.media3.internal.preview

import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItemSequence
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.ClipPace
import dev.jordond.filmstrip.media3.internal.CompositionClock
import dev.jordond.filmstrip.media3.internal.EffectWrapper
import dev.jordond.filmstrip.media3.internal.LiveSlot
import dev.jordond.filmstrip.media3.internal.SlotPace
import dev.jordond.filmstrip.media3.internal.SlotPin
import dev.jordond.filmstrip.media3.internal.SlotRestamp
import dev.jordond.filmstrip.media3.internal.SlotSwap
import dev.jordond.filmstrip.media3.internal.UNIT_SPEED_STEPS
import dev.jordond.filmstrip.media3.internal.UnwrappedEffects
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.exportRoute
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.isGap
import dev.jordond.filmstrip.media3.internal.kernelProcessors
import dev.jordond.filmstrip.media3.internal.liveGainProcessors
import dev.jordond.filmstrip.media3.internal.liveSlotFor
import dev.jordond.filmstrip.media3.internal.route.LOWER_LANE
import dev.jordond.filmstrip.media3.internal.route.LaneCapture
import dev.jordond.filmstrip.media3.internal.route.LaneCompositorSettings
import dev.jordond.filmstrip.media3.internal.route.LaneDrawMode
import dev.jordond.filmstrip.media3.internal.route.LaneMix
import dev.jordond.filmstrip.media3.internal.route.LanePicture
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.UPPER_LANE
import dev.jordond.filmstrip.media3.internal.toMedia3
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.drawsSameFormatAs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

/**
 * Where one clip sits on the composition's timeline, and what its own chain draws.
 *
 * The boundaries are media3's own: each item's presentation duration is read back off the sequence
 * the player runs rather than added up again from the trims, so a reader lands on the same frame
 * the player shows.
 *
 * @property start The composition time this clip starts at.
 * @property end The composition time the next one starts at.
 * @property item The media item, carrying its trim.
 * @property effects The clip's own chain, before the composition's runs.
 * @property still Whether the clip is a single picture rather than a run of samples, either a photo or the transparent
 * still a gap is laid as.
 * @property shown Each frame the item writes, as how far into the span it is written paired with where it sits in the
 * item, in order. Empty when the item runs its own frames at its speed.
 * @property speed The speed steps the item plays through this span at, counted from where the item opens.
 * @property lane The video sequence the clip is laid on, 0 unless a transition puts it on the second.
 */
@InternalFilmstripApi
public class Media3Span(
  public val start: Duration,
  public val end: Duration,
  public val item: MediaItem,
  public val effects: List<Effect>,
  public val still: Boolean,
  public val shown: List<Pair<Duration, Duration>>,
  public val speed: SpeedSteps,
  public val lane: Int,
) {
  /**
   * Whether this clip is on screen at [time].
   */
  public fun covers(time: Duration): Boolean = time in start..<end

  internal val clock: CompositionClock by lazy { CompositionClock(start, speed, shown) }

  /**
   * Where [time] falls inside the trimmed item, which is what a frame reader seeks to.
   *
   * With [shown] frames that is the position of the one written last at or before [time], which is the frame the
   * export shows there.
   */
  public fun positionIn(time: Duration): Duration {
    val offset = time - start
    if (shown.isEmpty()) {
      return speed.sourceOffsetAt(offset).coerceIn(Duration.ZERO, speed.sourceOffsetAt(end - start))
    }
    val found = shown.binarySearch { (written, _) -> written.compareTo(offset) }
    return shown[if (found >= 0) found else (-found - 2).coerceAtLeast(0)].second
  }
}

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
   * More than one needs a video graph that takes multiple inputs. The default single-input graph
   * logs a warning and draws the wrong picture instead of failing.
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
   * A position inside a transition between two clips is handed the clip on the first lane with the other as its
   * [Media3Readback.partner]. The partner is drawn through its own chain first, and the clip's chain mixes it in the
   * way the compositor does before the composition's chain runs.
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
    return positions.map { position ->
      val slot = outputSlotOf(position, rate)
      val draw = lanes?.drawAt(slot, 1, 1)

      fun onLane(lane: Int): Media3Span? = stamped.firstOrNull { it.lane == lane && it.covers(position) }
      val upper = onLane(UPPER_LANE)
      val lower = onLane(LOWER_LANE)
      if (lanes != null && draw?.mode != LaneDrawMode.Show && upper != null && lower != null) {
        val picture = LanePicture()
        val partner =
          Media3Readback(
            lower,
            lower.readbackChain(listOf(LaneCapture(picture)), lower.restampOf(position, rate)),
            null,
          )
        val mixed = listOf(LaneMix(picture, lanes, slot)) + compositionEffects
        Media3Readback(upper, upper.readbackChain(mixed, upper.restampOf(position, rate)), partner)
      } else {
        val span =
          (if (draw?.shownLane == LOWER_LANE) lower else upper)
            ?: stamped.firstOrNull { it.covers(position) }
            ?: stamped.last()
        Media3Readback(span, span.readbackChain(compositionEffects, span.restampOf(position, rate)), null)
      }
    }
  }

  /**
   * Swaps in the effect parameters [next] carries, for every frame drawn from here on.
   *
   * The plan is lowered again and matched position for position against the standing chain. A
   * color or geometry matrix is re-read by media3 on every draw, so those positions take the new
   * value. Anything else, an overlay or a fill pass, is fixed for the life of the graph and only
   * matches an identical re-lowering. A stream's audio effects are swapped in at the next block it plays,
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
          drawsFrames = true,
          route = route,
        )
      } catch (refused: Media3LoweringFailure) {
        return false
      }

    if (incoming.size != slots.size) return false
    val swaps = slots.indices.map { slots[it].swapTo(incoming[it]) ?: return false }
    val kernels = composition.kernelProcessors()
    val incomingKernels = lowered.kernelProcessors()
    if (kernels.keys != incomingKernels.keys) return false
    if (kernels.any { (stream, standing) -> standing.start != incomingKernels.getValue(stream).start }) return false
    val gains = composition.liveGainProcessors()
    val incomingGains = lowered.liveGainProcessors()
    if (gains.keys != incomingGains.keys) return false
    swaps.forEach(SlotSwap::install)
    kernels.forEach { (stream, standing) -> standing.swap(incomingKernels.getValue(stream).effects) }
    gains.forEach { (stream, standing) -> standing.swap(incomingGains.getValue(stream).gain) }
    resolved = next
    this.bounds = bounds
    return true
  }
}

/**
 * One clip and the whole chain a frame reader runs over it.
 *
 * @property span Where the clip sits on the composition's timeline.
 * @property effects The clip's own chain and the composition's, in the order a frame goes through
 *   them, on the composition's clock.
 * @property partner The clip on the other lane inside a transition, which a reader draws first, through its own chain
 * alone, for [effects] to mix in. Null outside a transition.
 */
@InternalFilmstripApi
public class Media3Readback(
  public val span: Media3Span,
  public val effects: List<Effect>,
  public val partner: Media3Readback?,
) {
  /**
   * The composition time a frame a reader answers with at [framePositionMs] into the item is drawn at.
   *
   * A reader floors its answer to the millisecond, and a slowed clip stretches each millisecond over many of the
   * composition's. So a frame the span shows is taken at its own position, which sits in the millisecond answered, and
   * drawn where the span writes it. Only a frame the span never shows, which a seek to the nearest sync sample can land
   * on, is taken at the millisecond.
   */
  public fun compositionTimeOf(framePositionMs: Long): Duration {
    val reported = framePositionMs.milliseconds
    val found = span.shown.binarySearch { (_, position) -> position.compareTo(reported) }
    val first = span.shown.getOrNull(if (found >= 0) found else -found - 1)?.second
    val shown = first?.takeIf { it < reported + 1.milliseconds }
    return span.clock.compositionTimeOf(shown ?: reported)
  }
}

private fun Media3Span.readbackChain(
  compositionEffects: List<Effect>,
  slot: SlotRestamp?,
): List<Effect> {
  val chain = effects + compositionEffects
  if (still) return chain
  val onSlot = slot?.let { listOf(it) + chain + it.inverse } ?: chain
  return listOf(clock) + onSlot + clock.itemClock
}

private fun Media3Span.restampOf(
  position: Duration,
  frameRate: FrameRate,
): SlotRestamp? {
  if (still || shown.isEmpty()) return null
  val written = clock.compositionTimeOf(positionIn(position)).inWholeMicroseconds
  val slot = outputSlotTime(outputSlotOf(position, frameRate), frameRate).inWholeMicroseconds
  return SlotRestamp(written, slot).takeIf { written != slot }
}

/**
 * Lowers this plan for a preview, keeping hold of every position a parameter change can reach.
 *
 * @param bounds The samples each clip decodes, read off its container by `readClips`, the same ones an export of
 * this plan lays its items by.
 * @param route The route the preview draws through, which places the fill and the signal pass the way an export on
 * that route does. Defaults to the route an export of this plan takes on this device.
 * @throws Media3LoweringFailure when a source cannot be lowered.
 */
@InternalFilmstripApi
public fun ResolvedComposition.toMedia3Preview(
  bounds: Media3ClipReads,
  route: Media3Route = exportRoute,
): Media3Preview {
  val slots = mutableListOf<LiveSlot>()
  val slotPin = SlotPin()
  val composition =
    toMedia3(
      EffectWrapper { effect -> liveSlotFor(effect).also(slots::add).effect },
      bounds,
      ownsAudioSpeed = false,
      exactLengths = false,
      liveGain = true,
      writesEverySlot = true,
      slotPin = slotPin,
      drawsFrames = true,
      route = route,
    )
  return Media3Preview(composition, composition.videoSpans(), slots, this, bounds, slotPin, route)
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
