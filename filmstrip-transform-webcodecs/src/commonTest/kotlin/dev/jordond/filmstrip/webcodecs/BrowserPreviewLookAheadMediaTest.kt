package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.preview.PREVIEW_LOOK_AHEAD
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.time.Duration

class BrowserPreviewLookAheadMediaTest : BrowserPreviewCase() {
  @Test
  fun aReadBackFrameLeavesTheLookAheadWhereItWas() =
    runTest {
      val preview = previewOf(compositionOf(MediaSource.ofBytes(rampClip())))

      try {
        preview.fillAhead(Duration.ZERO)
        val held = preview.buffered
        withClue("the look-ahead decoded nothing") { (held > 0) shouldBe true }

        preview.frameAt(frameTime(FRAMES - 1)).shouldNotBeNull()

        preview.buffered shouldBe held
      } finally {
        preview.release()
      }
    }

  @Test
  fun theLookAheadIsBoundedByFrameCount() =
    runTest {
      val preview = previewOf(compositionOf(MediaSource.ofBytes(rampClip())))

      try {
        preview.fillAhead(Duration.ZERO)

        withClue("the fixture is too short to reach the bound") { (FRAMES > PREVIEW_LOOK_AHEAD) shouldBe true }
        preview.buffered shouldBe PREVIEW_LOOK_AHEAD
      } finally {
        preview.release()
      }
    }

  @Test
  fun everyDecodedFrameIsClosedOnAFlush() =
    runTest {
      val preview = previewOf(compositionOf(MediaSource.ofBytes(rampClip())))

      try {
        preview.fillAhead(Duration.ZERO)
        withClue("the look-ahead decoded nothing") { (preview.openedFrames > 0) shouldBe true }

        preview.flush()

        preview.buffered shouldBe 0
        preview.closedFrames shouldBe preview.openedFrames
      } finally {
        preview.release()
      }
    }

  @Test
  fun everyDecodedFrameIsClosedOnRelease() =
    runTest {
      val preview = previewOf(compositionOf(MediaSource.ofBytes(rampClip())))

      preview.fillAhead(Duration.ZERO)
      preview.fillAhead(frameTime(PROBE_FRAMES.last()))
      withClue("the look-ahead decoded nothing") { (preview.openedFrames > 0) shouldBe true }

      preview.release()

      preview.buffered shouldBe 0
      preview.closedFrames shouldBe preview.openedFrames
      withClue("a released preview still drew a frame") { preview.frameAt(Duration.ZERO).shouldBeNull() }
    }

  @Test
  fun aReleaseStagedDuringAFillClosesEveryFrame() =
    runTest {
      val preview = previewOf(compositionOf(MediaSource.ofBytes(rampClip())))

      val filling = launch { preview.fillAhead(Duration.ZERO) }
      yield()
      preview.release()
      filling.join()

      withClue("the look-ahead decoded nothing") { (preview.openedFrames > 0) shouldBe true }
      preview.buffered shouldBe 0
      preview.closedFrames shouldBe preview.openedFrames
      withClue("a released preview still drew a frame") { preview.frameAt(Duration.ZERO).shouldBeNull() }
    }

  @Test
  fun aFlushStagedDuringAFillClosesEveryFrame() =
    runTest {
      val preview = previewOf(compositionOf(MediaSource.ofBytes(rampClip())))

      try {
        val filling = launch { preview.fillAhead(Duration.ZERO) }
        yield()
        preview.flush()
        filling.join()

        withClue("the look-ahead decoded nothing") { (preview.openedFrames > 0) shouldBe true }
        preview.buffered shouldBe 0
        preview.closedFrames shouldBe preview.openedFrames
      } finally {
        preview.release()
      }
    }
}
