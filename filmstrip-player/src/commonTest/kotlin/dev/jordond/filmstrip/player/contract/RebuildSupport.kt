package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionResult
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.fail
import kotlin.time.Duration

internal fun Composition.cutInTwo(frameRate: FrameRate): Composition {
  val clip = clips.firstOrNull() ?: fail("The fixture has no clip to cut.")
  val trim = clip.trim ?: fail("The fixture's first clip has no trim to cut.")
  val end = trim.endExclusive ?: fail("The fixture's first clip has no end to cut at.")
  val middle = trim.start + outputSlotTime(outputSlotOf((end - trim.start) / 2, frameRate), frameRate)
  val halves = listOf(clip.withTrim(TimeRange.of(trim.start, middle)), clip.withTrim(TimeRange.of(middle, end)))
  return withClips(halves + clips.drop(1))
}

internal fun Composition.shortenedTo(length: Duration): Composition {
  val clip = clips.firstOrNull() ?: fail("The fixture has no clip to shorten.")
  val start = clip.trim?.start ?: Duration.ZERO
  return withClips(listOf(clip.withTrim(TimeRange.of(start, start + length))))
}

internal fun ContractRecorder.reportedSince(from: Int): Duration =
  playheads.drop(from).lastOrNull() ?: fail("The engine reported no playhead after the rebuild.")

internal fun ContractRecorder.playheadsBeforeRebuild(mark: ContractMark): Int {
  val preparing = statesSince(mark).indexOfFirst { it.status == PlaybackStatus.Preparing }
  if (preparing < 0) fail("The engine did not go back through Preparing for the rebuild.")
  return playheadsAtStates[mark.states + preparing]
}

internal suspend fun PlayerEngine.seekAndWait(
  recorder: ContractRecorder,
  to: Duration,
) {
  val before = recorder.seekCompletions.size
  seekTo(to, SeekAccuracy.Exact)
  awaitContract("the seek to $to to complete") { recorder.seekCompletions.size > before }
}

internal suspend fun PlayerEngine.loadSeekable(
  recorder: ContractRecorder,
  composition: Composition,
): Duration {
  awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
  awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
  return recorder.lastState.duration ?: fail("The engine reported no duration to seek within.")
}
