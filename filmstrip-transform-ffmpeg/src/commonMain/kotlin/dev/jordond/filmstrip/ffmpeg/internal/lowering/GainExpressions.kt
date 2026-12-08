package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import kotlin.time.Duration

internal fun volumeExpressions(
  gain: ResolvedGain,
  opens: String? = null,
): List<String> {
  val segments = gain.segments
  val clock = if (opens != null) "(t+$opens)" else "t"
  if (segments.size <= EXPRESSION_SEGMENTS) return listOf(gainExpression(segments, clock))

  return segments.chunked(EXPRESSION_SEGMENTS).map { run ->
    gainExpression(
      buildList {
        if (run.first().start > gain.start) add(GainSegment(gain.start, run.first().start, 1f, 1f))
        addAll(run)
        if (run.last().end < gain.end) add(GainSegment(run.last().end, gain.end, 1f, 1f))
      },
      clock,
    )
  }
}

private fun gainExpression(
  segments: List<GainSegment>,
  clock: String,
): String {
  var expression = segmentExpression(segments.last(), clock)
  for (index in segments.lastIndex - 1 downTo 0) {
    val next = formatSeconds(segments[index + 1].start.seconds())
    expression = "if(lt($clock,$next),${segmentExpression(segments[index], clock)},$expression)"
  }
  return expression
}

private fun segmentExpression(
  segment: GainSegment,
  clock: String,
): String {
  val span = segment.end - segment.start
  if (segment.isFlat || span <= Duration.ZERO) return segment.endGain.toString()
  val start = formatSeconds(segment.start.seconds())
  val length = formatSeconds(span.seconds())
  return "${segment.startGain}+(${segment.endGain}-${segment.startGain})*clip(($clock-$start)/$length,0,1)"
}

internal const val EXPRESSION_SEGMENTS = 48
