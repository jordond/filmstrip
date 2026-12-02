package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.transform.internal.negotiation.storedSizeOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip

internal fun ResolvedClip.squaringNodes(): List<FilterNode> {
  val video = info.video ?: return emptyList()
  val shown = video.displaySize
  if (shown == storedSizeOf(video)) return emptyList()
  return listOf(
    FilterNode("scale", "w" to "${shown.width}", "h" to "${shown.height}"),
    FilterNode("setsar", "r" to "1"),
  )
}
