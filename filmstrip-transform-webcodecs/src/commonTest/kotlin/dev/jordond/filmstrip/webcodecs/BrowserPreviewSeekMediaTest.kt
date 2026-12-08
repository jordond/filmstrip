package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.KeyAsk
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class BrowserPreviewSeekMediaTest : BrowserPreviewCase() {
  @Test
  fun theNeighboursOfATimeBetweenTwoSyncSamplesAreBoth() =
    runTest {
      val source = MediaSource.ofBytes(keyedClip())
      val preview = previewOf(Composition(tracks = listOf(Track(listOf(Clip(source)))), audio = AudioSpec.Remove))

      try {
        val neighbours = preview.syncNeighbours(source, KeyAsk(KEY_GAP / 2, Duration.ZERO, KEY_GAP)).shouldNotBeNull()

        neighbours.before shouldBe Duration.ZERO
        neighbours.after shouldBe KEY_GAP
      } finally {
        preview.release()
      }
    }

  @Test
  fun aSyncSampleOutsideTheReachIsNotReturned() =
    runTest {
      val source = MediaSource.ofBytes(keyedClip())
      val preview = previewOf(Composition(tracks = listOf(Track(listOf(Clip(source)))), audio = AudioSpec.Remove))

      try {
        val at = KEY_GAP / 2
        val tight = preview.syncNeighbours(source, KeyAsk(at, at - 100.milliseconds, at + 100.milliseconds))

        val none = tight.shouldNotBeNull()
        none.before.shouldBeNull()
        none.after.shouldBeNull()
      } finally {
        preview.release()
      }
    }

  @Test
  fun aTimeOnASyncSampleHasItAsBeforeAndTheNextAsAfter() =
    runTest {
      val source = MediaSource.ofBytes(keyedClip())
      val preview = previewOf(Composition(tracks = listOf(Track(listOf(Clip(source)))), audio = AudioSpec.Remove))

      try {
        val neighbours =
          preview
            .syncNeighbours(
              source,
              KeyAsk(Duration.ZERO, Duration.ZERO, KEY_GAP * 2),
            ).shouldNotBeNull()

        neighbours.before shouldBe Duration.ZERO
        neighbours.after shouldBe KEY_GAP
      } finally {
        preview.release()
      }
    }

  @Test
  fun aReleasedPreviewReadsNothing() =
    runTest {
      val source = MediaSource.ofBytes(keyedClip())
      val preview = previewOf(Composition(tracks = listOf(Track(listOf(Clip(source)))), audio = AudioSpec.Remove))
      preview.release()

      preview.syncNeighbours(source, KeyAsk(KEY_GAP / 2, Duration.ZERO, KEY_GAP)).shouldBeNull()
    }

  private suspend fun keyedClip(): ByteArray =
    makeClip(width = WIDTH, height = HEIGHT, frames = KEY_FRAME_FRAMES, frameRate = FrameRate.of(FRAME_RATE)) {
      index,
      _,
      ->
      keyed(index)
    }

  private companion object {
    const val KEY_FRAME_FRAMES = 45
    val KEY_GAP = 1.seconds

    fun keyed(index: Int): Rgb = Rgb(RAMP_BASE + index, RAMP_BASE + index, MAX_CHANNEL - index)
  }
}
