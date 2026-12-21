package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.ClipKey
import dev.jordond.filmstrip.webcodecs.internal.FrameStream
import dev.jordond.filmstrip.webcodecs.internal.FrameWindow
import dev.jordond.filmstrip.webcodecs.internal.SourceReader
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test

class FrameWindowMediaTest {
  @Test
  fun fillingStopsAtTheWindowsCapacity() =
    runTest {
      val window = seated(FrameWindow(CAPACITY))

      window.fill()

      window.size shouldBe CAPACITY
      window.opened shouldBe CAPACITY
      window.holds(CLIP) shouldBe true
      window.assertClearedClean()
    }

  @Test
  fun advancingDropsWhatThePlayheadLeftAndAnswersWithTheNearerFrame() =
    runTest {
      val window = seated(FrameWindow(WIDE))
      val early = frameUs(SEVENTH) + FRAME_US / 4
      val late = frameUs(SEVENTH) + FRAME_US * 3 / 4

      window.advanceTo(frameUs(3) + FRAME_US / 4)
      window.closed shouldBe 0
      window.advanceTo(early)

      window.closed shouldBe 4
      assertNear(frameUs(SEVENTH), window.nearest(early).shouldNotBeNull().microsecondTimestamp)
      assertNear(frameUs(SEVENTH + 1), window.nearest(late).shouldNotBeNull().microsecondTimestamp)
      window.assertClearedClean()
    }

  @Test
  fun advancingStopsAtTheWindowsCapacity() =
    runTest {
      val window = seated(FrameWindow(CAPACITY))

      window.advanceTo(frameUs(SEVENTH))

      window.size shouldBe CAPACITY
      assertNear(frameUs(CAPACITY - 1), window.nearest(frameUs(SEVENTH)).shouldNotBeNull().microsecondTimestamp)
      window.assertClearedClean()
    }

  @Test
  fun aWindowStoppedAtItsBoundDoesNotReachThePlayhead() =
    runTest {
      val window = seated(FrameWindow(CAPACITY))

      window.advanceTo(frameUs(SEVENTH))
      window.reaches(frameUs(SEVENTH)) shouldBe false
      window.reaches(frameUs(CAPACITY - 2)) shouldBe true

      window.assertClearedClean()
    }

  @Test
  fun aDrainedWindowReachesEveryPlayheadPastItsEnd() =
    runTest {
      val window = seated(FrameWindow(CAPACITY))

      repeat(FRAMES) { window.advanceTo(frameUs(FRAMES + 5)) }
      window.reaches(frameUs(FRAMES + 5)) shouldBe true

      window.assertClearedClean()
    }

  @Test
  fun aPlayheadBehindEverythingHeldFindsNoFrame() =
    runTest {
      val window = seated(FrameWindow(WIDE))
      window.advanceTo(frameUs(3) + FRAME_US / 4)
      window.advanceTo(frameUs(SEVENTH) + FRAME_US / 4)

      window.startsAfter(frameUs(2)) shouldBe true
      window.nearest(frameUs(2)).shouldBeNull()
      window.startsAfter(frameUs(SEVENTH)) shouldBe false
      window.assertClearedClean()
    }

  @Test
  fun aDrainedClipKeepsItsLastFrame() =
    runTest {
      val window = seated(FrameWindow(CAPACITY))

      repeat(FRAMES) { window.advanceTo(frameUs(FRAMES + 5)) }

      window.size shouldBe 1
      assertNear(frameUs(FRAMES - 1), window.nearest(frameUs(FRAMES + 5)).shouldNotBeNull().microsecondTimestamp)
      window.holds(CLIP) shouldBe true
      window.holds(OTHER_CLIP) shouldBe false
      window.assertClearedClean()
    }

  @Test
  fun seatingAnotherClipClosesEverythingTheLastOneHeld() =
    runTest {
      val window = seated(FrameWindow(CAPACITY))
      window.fill()

      window.seat(OTHER_CLIP, stream())

      window.key shouldBe OTHER_CLIP
      window.size shouldBe 0
      window.closed shouldBe window.opened
      window.holds(CLIP) shouldBe false
      window.assertClearedClean()
    }

  private suspend fun seated(window: FrameWindow): FrameWindow = window.also { it.seat(CLIP, stream()) }

  private suspend fun stream(): FrameStream {
    val reader =
      withClue("the generated clip did not open") {
        SourceReader.of(MediaSource.ofBytes(clip())).shouldNotBeNull()
      }
    return withClue("the generated clip has no video") {
      reader.frames(0.0, Double.POSITIVE_INFINITY).shouldNotBeNull()
    }
  }

  private suspend fun clip(): ByteArray =
    bytes ?: makeClip(frames = FRAMES, frameRate = FrameRate.of(RATE)).also { bytes = it }

  private fun FrameWindow.assertClearedClean() {
    clear()
    size shouldBe 0
    key.shouldBeNull()
    withClue("the window opened $opened frames and closed $closed") { closed shouldBe opened }
  }

  private fun assertNear(
    expected: Double,
    actual: Double,
  ) {
    withClue("expected a frame at $expected, got $actual") { (abs(expected - actual) < FRAME_US / 4) shouldBe true }
  }

  private fun frameUs(index: Int): Double = index * FRAME_US

  private companion object {
    const val FRAMES = 12
    const val RATE = 30
    const val CAPACITY = 4
    const val WIDE = 8
    val CLIP = ClipKey(0, 2)
    val OTHER_CLIP = ClipKey(0, 3)
    const val SEVENTH = 6
    const val FRAME_US = 1_000_000.0 / RATE
    var bytes: ByteArray? = null
  }
}
