@file:OptIn(InternalFilmstripApi::class)

package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.transitionLeadOf
import kotlin.time.Duration

internal fun transitionRoomOf(
  clips: List<ClipEdit>,
  id: ClipId,
): Duration {
  val index = clips.indexOfFirst { it.id == id }
  val length = clips.getOrNull(index)?.duration ?: return Duration.ZERO
  val following = clips.getOrNull(index + 1)
  val tail = transitionLeadOf(if (following == null) clips[index].transitionOut else following.transition)
  val before = clips.getOrNull(index - 1)
  val beforeRoom = before?.let { (it.duration ?: Duration.ZERO) - transitionLeadOf(it.transition) } ?: length
  return minOf(length - tail, beforeRoom).coerceAtLeast(Duration.ZERO)
}

internal fun transitionOutRoomOf(
  clips: List<ClipEdit>,
  id: ClipId,
): Duration {
  val clip = clips.firstOrNull { it.id == id } ?: return Duration.ZERO
  val length = clip.duration ?: return Duration.ZERO
  return (length - transitionLeadOf(clip.transition)).coerceAtLeast(Duration.ZERO)
}

internal fun Clip.withEdgesOf(
  edit: ClipEdit,
  last: Boolean,
): Clip = withTransitionIn(edit.transition).withTransitionOut(edit.transitionOut.takeIf { last })
