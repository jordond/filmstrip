package dev.jordond.filmstrip.media3.internal.preview

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.media3.internal.UnwrappedEffects
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.route.FIRST_LANE
import dev.jordond.filmstrip.media3.internal.route.LaneCapture
import dev.jordond.filmstrip.media3.internal.route.LaneCompositorSettings
import dev.jordond.filmstrip.media3.internal.route.LaneDrawMode
import dev.jordond.filmstrip.media3.internal.route.LaneMix
import dev.jordond.filmstrip.media3.internal.route.LanePicture
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.SECOND_LANE
import dev.jordond.filmstrip.media3.internal.route.drawsAt
import dev.jordond.filmstrip.media3.internal.toMedia3
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration

/**
 * A plan a frame reader draws single frames from, holding only what each run of positions is lowered from.
 *
 * Nothing is lowered until [readbacksAt] is called, so holding one costs the plan and the samples its clips decode,
 * not a graph.
 *
 * @property resolved The plan the frames are drawn from.
 * @property bounds The samples each clip decodes, read off its container by `readClips`.
 * @property route The route the frames are drawn through.
 */
@InternalFilmstripApi
public class Media3ReadbackPlan(
  public val resolved: ResolvedComposition,
  public val bounds: Media3ClipReads,
  public val route: Media3Route,
) {
  /**
   * What a frame reader runs to draw each of [positions], off one lowering.
   *
   * Everything `Media3Preview.readbacksAt` documents about the chain, the stamped media id, gaps and transitions
   * holds here.
   *
   * @param positions The composition times to draw.
   * @param revision What this edit's frames are decided by, from `effectsRevision`.
   * @return one request per entry in [positions], or null where the timeline draws nothing at all.
   * @throws Media3LoweringFailure when a source cannot be lowered.
   */
  public fun readbacksAt(
    positions: List<Duration>,
    revision: Long,
  ): List<Media3Readback>? = resolved.readbacksAt(bounds, route, positions, revision)
}

internal fun ResolvedComposition.readbacksAt(
  bounds: Media3ClipReads,
  route: Media3Route,
  positions: List<Duration>,
  revision: Long,
): List<Media3Readback>? {
  val fresh =
    toMedia3(
      UnwrappedEffects,
      bounds,
      ownsAudioSpeed = false,
      exactLengths = false,
      drawsFrames = true,
      route = route,
    )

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

  val rate = output.frameRate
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
