package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Which cells count as joining clips, read off the edit a cell holds.
 *
 * Camel case test names, for the reason [PlayerEngineContractTest] gives.
 */
class ShortClipCellsTest {
  private val source = MediaSource.Solid(0, 1.seconds)

  private fun cellOf(vararg cuts: Cut) = Cell(editOf(source, runOf(*cuts)), emptyList())

  @Test
  fun aRunOfOneCutJoinsNoClips() {
    cellOf(OPENING).joinsClips shouldBe false
  }

  @Test
  fun aRunOfTwoCutsJoinsClips() {
    cellOf(OPENING, CLOSING).joinsClips shouldBe true
  }

  @Test
  fun aRunOfThreeCutsJoinsClips() {
    val middle = Cut(TimeRange.of(HALF_SECOND * 2, HALF_SECOND * 3), SPED_UP)

    cellOf(OPENING, middle, CLOSING).joinsClips shouldBe true
  }

  @Test
  fun oneClipUnderAnAudioBedOfTwoJoinsNoClips() {
    val half = TimeRange.of(Duration.ZERO, HALF_SECOND)
    val bed = Track(listOf(Clip(source, half), Clip(source, half)), content = TrackContent.Audio)
    val edit = Composition(listOf(Track(listOf(Clip(source, half))), bed))

    Cell(edit, emptyList()).joinsClips shouldBe false
  }
}
