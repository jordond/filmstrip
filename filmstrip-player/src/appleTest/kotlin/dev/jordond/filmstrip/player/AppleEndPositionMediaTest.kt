package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.LoopEndContract
import kotlinx.coroutines.test.TestResult
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

class AppleEndPositionMediaTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a play to an end between two ticks of the item clock reports the duration`(): TestResult =
    LoopEndContract({
      AppleEngineUnderTest(it) { _, _ -> }
    }, endingOffTick(), FrameRate.of(FIXTURE_FRAME_RATE)).endsAtTheDuration()

  private fun endingOffTick(): Composition {
    val range = TimeRange.of(Duration.ZERO, CLIP_LENGTH + OFF_TICK)
    return Composition(tracks = listOf(Track(listOf(Clip(MediaSource.ofPath(appleFixtureClip()), range)))))
  }

  private companion object {
    val OFF_TICK = 100.microseconds
  }
}
