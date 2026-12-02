package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import kotlin.time.Duration

internal fun volumeExpressions(gain: ResolvedGain): List<String> {
  val segments = gain.segments
  if (segments.size <= EXPRESSION_SEGMENTS) return listOf(gainExpression(segments))

  return segments.chunked(EXPRESSION_SEGMENTS).map { run ->
    gainExpression(
      buildList {
        if (run.first().start > gain.start) add(GainSegment(gain.start, run.first().start, 1f, 1f))
        addAll(run)
        if (run.last().end < gain.end) add(GainSegment(run.last().end, gain.end, 1f, 1f))
      },
    )
  }
}

private fun gainExpression(segments: List<GainSegment>): String {
  var expression = segmentExpression(segments.last())
  for (index in segments.lastIndex - 1 downTo 0) {
    val next = formatSeconds(segments[index + 1].start.seconds())
    expression = "if(lt(t,$next),${segmentExpression(segments[index])},$expression)"
  }
  return expression
}

private fun segmentExpression(segment: GainSegment): String {
  val span = segment.end - segment.start
  if (segment.isFlat || span <= Duration.ZERO) return segment.endGain.toString()
  val start = formatSeconds(segment.start.seconds())
  val length = formatSeconds(span.seconds())
  return "${segment.startGain}+(${segment.endGain}-${segment.startGain})*clip((t-$start)/$length,0,1)"
}

internal const val EXPRESSION_SEGMENTS = 48
