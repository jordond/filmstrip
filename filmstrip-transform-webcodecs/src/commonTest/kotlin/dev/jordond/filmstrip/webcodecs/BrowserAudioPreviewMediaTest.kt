@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserAudioPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(ExperimentalFilmstripApi::class)
class BrowserAudioPreviewMediaTest : BrowserAudioPreviewCase() {
  @Test
  fun aPumpBeforeStartSchedulesNothing() =
    runTest {
      val reads = TrackReads()
      val preview = BrowserAudioPreview(reads::tracks, SourceCache())

      try {
        preview.pump(Duration.ZERO)

        reads.count shouldBe 0
      } finally {
        preview.release()
      }
    }

  @Test
  fun aStartSchedulesTheLookAheadAWindowAtATime() =
    runTest {
      val reads = TrackReads()
      val preview = BrowserAudioPreview(reads::tracks, SourceCache())

      try {
        preview.start(FROM)

        reads.count shouldBe 2
      } finally {
        preview.release()
      }
    }

  @Test
  fun aPumpSchedulesOnlyWhatCameInsideTheLookAheadSinceTheLast() =
    runTest {
      val reads = TrackReads()
      val preview = BrowserAudioPreview(reads::tracks, SourceCache())

      try {
        preview.start(FROM)
        preview.pump(FROM + 100.milliseconds)
        reads.count shouldBe 3

        preview.pump(FROM + 100.milliseconds)
        reads.count shouldBe 3

        preview.pump(FROM + 700.milliseconds)
        reads.count shouldBe 6
      } finally {
        preview.release()
      }
    }

  @Test
  fun aStoppedPreviewSchedulesNothingFurther() =
    runTest {
      val reads = TrackReads()
      val preview = BrowserAudioPreview(reads::tracks, SourceCache())

      try {
        preview.start(FROM)
        preview.stop()
        preview.pump(FROM + 2.seconds)

        reads.count shouldBe 2
      } finally {
        preview.release()
      }
    }

  @Test
  fun aStopDuringAStartSchedulesNoFurtherWindow() =
    runTest {
      lateinit var preview: BrowserAudioPreview
      val reads = TrackReads(onRead = { preview.stop() })
      preview = BrowserAudioPreview(reads::tracks, SourceCache())

      try {
        preview.start(FROM)

        reads.count shouldBe 1
      } finally {
        preview.release()
      }
    }

  @Test
  fun aStartDuringAStalePassKeepsItsOwnWindowCursor() =
    runTest {
      lateinit var preview: BrowserAudioPreview
      var restarted = false
      val reads =
        TrackReads(onRead = {
          if (!restarted) {
            restarted = true
            launch(start = CoroutineStart.UNDISPATCHED) { preview.start(LATER) }
          }
        })
      preview = BrowserAudioPreview(reads::tracks, SourceCache())

      try {
        preview.start(FROM)
        reads.count shouldBe 3

        preview.pump(LATER)
        reads.count shouldBe 3
      } finally {
        preview.release()
      }
    }

  @Test
  fun aStartAnchorsThePlayheadWhereItWasAskedFor() =
    runTest {
      val preview = BrowserAudioPreview({ emptyList() }, SourceCache())

      try {
        preview.start(FROM)

        val position = preview.position
        withClue("the playhead read $position after a start at $FROM") {
          (position >= FROM && position < FROM + 1.seconds) shouldBe true
        }
      } finally {
        preview.release()
      }
    }

  @Test
  fun aReleasedPreviewDoesNotStartAgain() =
    runTest {
      val reads = TrackReads()
      val preview = BrowserAudioPreview(reads::tracks, SourceCache())

      preview.release()
      preview.release()
      preview.start(FROM)
      preview.pump(FROM)

      reads.count shouldBe 0
      withClue("a released preview moved its playhead to ${preview.position}") {
        (preview.position < FROM) shouldBe true
      }
    }

  @Test
  fun aSeekMidClipOpensTheAudioWhereTheSharedFunctionsSay() =
    runTest {
      val clip = spedClip(steppedSource(), speed = 1.5)

      listOf(0.3.seconds, 0.8.seconds).forEach { seek ->
        val slices = scheduledFrom(clip, seek)

        withClue("a seek to $seek, source ${clip.sourceTimeAt(seek)}") {
          slices.first().opensAtSeconds shouldBe (seek.toDouble(DurationUnit.SECONDS) plusOrMinus FRAME_SECONDS)
          val expected = if (clip.sourceTimeAt(seek) < TONE_STEP) LOW_HZ else HIGH_HZ
          slices.joined().dominantHz(RATE) shouldBe (expected plusOrMinus DOMINANT_STEP_HZ)
        }
      }
    }
}
