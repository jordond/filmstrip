package dev.jordond.filmstrip.media3.internal.alpha

import kotlin.math.abs

internal interface AlphaPayloads {
  fun peek(): AlphaPayload?

  fun next(): AlphaPayload?

  fun seekTo(sourceUs: Long)
}

internal interface AlphaDecoder {
  val drained: Boolean

  fun arm()

  fun offer(payload: AlphaPayload): Boolean

  fun end(): Boolean

  fun take(): AlphaPlane?

  fun flush()
}

internal class AlphaPlaneJoin(
  private val payloads: AlphaPayloads,
  private val decoder: AlphaDecoder,
  private val reorder: Int,
  private val opaque: (timeUs: Long) -> AlphaPlane,
) {
  private val waiting = mutableListOf<Long>()
  private val bare = mutableListOf<Long>()
  private var shown: AlphaPlane? = null
  private var past: AlphaPlane? = null
  private var restartedUs: Long? = null
  private var spacingUs = DEFAULT_SPACING_US
  private var ended = false

  fun planeAt(sourceTimeUs: Long): AlphaPlane {
    decoder.arm()
    if (mustRestartFor(sourceTimeUs)) restartAt(sourceTimeUs)
    val until = sourceTimeUs + ALPHA_JOIN_SLACK_US
    while (!settlesAt(sourceTimeUs)) {
      val plane = if (waiting.isEmpty()) null else decoder.take()
      if (plane != null) {
        arrived(plane, until)
        continue
      }
      if (decoder.drained) waiting.clear()
      if (feed(until) == Feed.Done && waiting.none { it <= until }) break
    }
    return shown?.takeIf { it.isAt(sourceTimeUs) } ?: opaque(sourceTimeUs)
  }

  private fun mustRestartFor(sourceTimeUs: Long): Boolean {
    val floor = shown?.timeUs ?: restartedUs ?: return true
    if (sourceTimeUs < floor - ALPHA_JOIN_SLACK_US) return true
    val reached = past?.let { sourceTimeUs <= it.timeUs + ALPHA_JOIN_SLACK_US } == true
    return !reached && sourceTimeUs - floor > spacingUs * ALPHA_FORWARD_DECODE_FRAMES
  }

  private fun restartAt(sourceTimeUs: Long) {
    payloads.seekTo(sourceTimeUs)
    decoder.flush()
    waiting.clear()
    bare.clear()
    shown = null
    past = null
    ended = false
    restartedUs = sourceTimeUs
  }

  private fun settlesAt(sourceTimeUs: Long): Boolean {
    val until = sourceTimeUs + ALPHA_JOIN_SLACK_US
    bare.filter { it <= until }.maxOrNull()?.let { latest ->
      bare.removeAll { it <= until }
      show(opaque(latest))
    }
    past?.takeIf { it.timeUs <= until }?.let {
      past = null
      show(it)
    }
    return past != null || shown?.isAt(sourceTimeUs) == true
  }

  private fun arrived(
    plane: AlphaPlane,
    until: Long,
  ) {
    waiting.removeAll { it <= plane.timeUs }
    if (plane.timeUs > until) past = plane else show(plane)
  }

  private fun show(plane: AlphaPlane) {
    val before = shown
    if (before != null && plane.timeUs <= before.timeUs) return
    if (before != null) spacingUs = plane.timeUs - before.timeUs
    shown = plane
  }

  private fun feed(until: Long): Feed {
    val next = payloads.peek() ?: return feedEnd()
    if (next.timeUs > until && (waiting + bare).count { it > until } >= reorder) return Feed.Done
    if (next.bytes == null) {
      payloads.next()
      bare += next.timeUs
      return Feed.Fed
    }
    if (waiting.size >= maxOf(reorder, 1)) return Feed.Done
    val before = shown
    if (reorder == 0 && next.isKey && before != null && next.timeUs > before.timeUs) decoder.flush()
    if (!decoder.offer(next)) return Feed.Full
    payloads.next()
    waiting += next.timeUs
    return Feed.Fed
  }

  private fun feedEnd(): Feed {
    if (waiting.isEmpty() || ended) return Feed.Done
    ended = decoder.end()
    return Feed.Full
  }

  private fun AlphaPlane.isAt(sourceTimeUs: Long): Boolean = abs(timeUs - sourceTimeUs) <= ALPHA_JOIN_SLACK_US

  private enum class Feed { Fed, Full, Done }
}

internal const val ALPHA_JOIN_SLACK_US: Long = 1_000L

internal const val ALPHA_FORWARD_DECODE_FRAMES: Int = 8

internal const val ALPHA_REORDER_FRAMES: Int = 16

private const val DEFAULT_SPACING_US = 50_000L
