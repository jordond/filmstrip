package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.GraphLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

abstract class TransitionLoweringCase : GraphLoweringCase() {
  internal val rate = FrameRate.of(GRID_RATE)
  internal val coral = ArgbColor(0xFFFF7F50.toInt())
  internal val half = 200.milliseconds
  internal val frame = Size(1920, 1080)

  internal fun edge(
    window: TimeRange,
    kind: TransitionKind = TransitionKind.Dissolve,
  ): ResolvedTransition =
    ResolvedTransition(
      kind = kind,
      window = window,
      slots = outputSlotsOf(window, rate),
      easing = Easing.Linear,
      partner = TransitionPartner.Colour(coral),
    )

  internal fun ResolvedClip.edged(
    transitionIn: ResolvedTransition? = null,
    transitionOut: ResolvedTransition? = null,
    lane: Int = 0,
  ): ResolvedClip =
    ResolvedClip(
      source = source,
      info = info,
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = span,
      sourceIndex = sourceIndex,
      lane = lane,
      placement = placement,
      transitionIn = transitionIn,
      transitionOut = transitionOut,
    )

  internal fun fadeThroughTrack(
    start: Duration = Duration.ZERO,
    kind: TransitionKind = TransitionKind.Dissolve,
  ): ResolvedTrack {
    val plain = gridTrack(listOf(1.seconds, 1.seconds), start)
    val (first, second) = plain.clips
    val join = second.span.start
    return ResolvedTrack(
      content = plain.content,
      looping = false,
      start = plain.start,
      clips =
        listOf(
          first.edged(transitionOut = edge(TimeRange(join - half, join), kind)),
          second.edged(transitionIn = edge(TimeRange(join, join + half), kind)),
        ),
      layer = null,
    )
  }

  internal fun clipEdge(
    window: TimeRange,
    partner: Int,
    kind: TransitionKind = TransitionKind.Dissolve,
  ): ResolvedTransition =
    ResolvedTransition(
      kind = kind,
      window = window,
      slots = outputSlotsOf(window, rate),
      easing = Easing.Linear,
      partner = TransitionPartner.Clip(partner),
    )

  internal fun dissolveTrack(
    lengths: List<Duration>,
    start: Duration = Duration.ZERO,
    closing: ResolvedTransition? = null,
    kinds: List<TransitionKind> = emptyList(),
  ): ResolvedTrack {
    val plain = gridTrack(lengths, start)
    var shift = Duration.ZERO
    val laid =
      plain.clips.mapIndexed { index, clip ->
        if (index > 0) shift += half
        val span = TimeRange.of(clip.span.start - shift, clip.span.endExclusive!! - shift)
        val kind = kinds.getOrElse(index - 1) { TransitionKind.Dissolve }
        val opens = if (index > 0) clipEdge(TimeRange(span.start, span.start + half), index - 1, kind) else null
        val closes =
          if (index < lengths.lastIndex) {
            clipEdge(
              TimeRange(span.endExclusive!! - half, span.endExclusive!!),
              index + 1,
              kinds.getOrElse(index) { TransitionKind.Dissolve },
            )
          } else {
            closing
          }
        loopedClip(Duration.ZERO, lengths[index], span.start, index).edged(opens, closes, lane = index % 2)
      }
    return ResolvedTrack(plain.content, false, plain.start, laid, layer = null)
  }

  internal fun invocationOf(composition: ResolvedComposition): Invocation =
    GraphLowering(composition, hdrPixelFormat = null, loopedReads = loopedSourcesFor(composition)).build()

  internal fun hdrInvocationOf(composition: ResolvedComposition): Invocation =
    GraphLowering(composition, hdrPixelFormat = HDR_FORMAT, loopedReads = loopedSourcesFor(composition)).build()

  internal fun ResolvedComposition.withEffects(effects: List<ResolvedEffect>): ResolvedComposition =
    copy(effects = effects)

  internal fun ResolvedComposition.keptOn(transfer: HdrTransfer): ResolvedComposition = copy(transfer = transfer)

  private fun ResolvedComposition.copy(
    effects: List<ResolvedEffect> = compositionEffects,
    transfer: HdrTransfer? = hdrTransfer,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks = tracks,
      compositionEffects = effects,
      output = output,
      layoutSize = layoutSize,
      fill = fill,
      duration = duration,
      hdr = hdr,
      hdrTransfer = transfer,
      path = path,
      audio = audio,
      adjustments = adjustments,
      encoderName = encoderName,
    )

  internal fun InputSource.isColour(): Boolean = this is InputSource.Generated && description.startsWith("color=")

  internal companion object {
    const val HDR_FORMAT = "yuv420p10le"
  }
}
