package dev.jordond.filmstrip.media3.internal.alpha

import kotlin.math.abs

internal interface AlphaPayloads {
  fun peek(): AlphaPayload?

  fun next(): AlphaPayload?

  fun seekTo(sourceUs: Long)
}

internal class AlphaPlaneJoin(
  private val payloads: AlphaPayloads,
  private val decode: (AlphaPayload) -> AlphaPlane,
  private val flush: () -> Unit,
  private val opaque: (timeUs: Long) -> AlphaPlane,
) {
  private var current: AlphaPlane? = null
  private var spacingUs = DEFAULT_SPACING_US

  fun planeAt(sourceTimeUs: Long): AlphaPlane {
    val shown = current
    if (shown == null || sourceTimeUs < shown.timeUs - ALPHA_JOIN_SLACK_US || jumpsAhead(shown, sourceTimeUs)) {
      restartAt(sourceTimeUs)
    }
    while (true) {
      val next = payloads.peek() ?: break
      if (next.timeUs > sourceTimeUs + ALPHA_JOIN_SLACK_US) break
      payloads.next()
      show(next)
    }
    val plane = checkNotNull(current)
    return if (abs(plane.timeUs - sourceTimeUs) <= ALPHA_JOIN_SLACK_US) plane else opaque(sourceTimeUs)
  }

  private fun jumpsAhead(
    shown: AlphaPlane,
    sourceTimeUs: Long,
  ): Boolean = sourceTimeUs - shown.timeUs > spacingUs * ALPHA_FORWARD_DECODE_FRAMES

  private fun restartAt(sourceTimeUs: Long) {
    payloads.seekTo(sourceTimeUs)
    flush()
    current = null
  }

  private fun show(payload: AlphaPayload) {
    val before = current
    val bytes = payload.bytes
    if (bytes == null) {
      current = opaque(payload.timeUs)
    } else {
      if (payload.isKey && before != null && payload.timeUs > before.timeUs) flush()
      current = decode(payload)
    }
    if (before != null && payload.timeUs > before.timeUs) spacingUs = payload.timeUs - before.timeUs
  }
}

internal const val ALPHA_JOIN_SLACK_US: Long = 1_000L

internal const val ALPHA_FORWARD_DECODE_FRAMES: Int = 8

private const val DEFAULT_SPACING_US = 50_000L
