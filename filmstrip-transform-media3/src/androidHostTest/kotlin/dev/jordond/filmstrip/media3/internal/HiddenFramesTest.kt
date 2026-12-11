package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.preview.Media3Preview
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class HiddenFramesTest {
  @BeforeTest
  fun stubAndroid() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @AfterTest
  fun releaseAndroid() {
    unmockkAll()
  }

  @Test
  fun `the frame ahead of a slot is hidden and the one on it is not`() {
    val preview = slowedPreview()

    preview.hideFrames(slot(2), slot(4)) {} shouldBe false

    preview.hides(2) shouldBe true
    preview.hides(0) shouldBe false
    preview.hides(4) shouldBe false
  }

  @Test
  fun `a frame a microsecond off its slot is hidden with it`() {
    val preview = slowedPreview()

    preview.hideFrames(slot(2), slot(4)) {}

    preview.hidden.hides(slot(2).inWholeMicroseconds - 1) shouldBe true
    preview.hidden.hides(slot(4).inWholeMicroseconds - 1) shouldBe false
  }

  @Test
  fun `more frames than the replay cache has room for are hidden and wait on a reseek`() {
    val preview = slowedPreview()
    var reseeks = 0

    preview.hideFrames(slot(0), slot(4)) { reseeks++ } shouldBe true

    preview.hides(0) shouldBe true
    preview.hides(2) shouldBe true
    preview.hidden.kept()
    reseeks shouldBe 1
  }

  @Test
  fun `letting go of the pinned slot shows every frame`() {
    val preview = slowedPreview()
    preview.hideFrames(slot(2), slot(4)) {}

    preview.pinSlot(slot(4))
    preview.hides(2) shouldBe true
    preview.pinSlot(null)

    preview.hides(2) shouldBe false
  }

  private fun slowedPreview(): Media3Preview {
    val clip = resolvedClip(RATE, 1.seconds, speed = 0.5)
    return resolvedTrack(listOf(clip), frameRate = FrameRate.of(RATE))
      .toMedia3Preview(readsOf(listOf(clip), samplesAt(sourceRate = RATE, seconds = 4)), Media3Route.Single)
  }

  private fun Media3Preview.hides(slot: Long): Boolean = hidden.hides(slot(slot).inWholeMicroseconds)

  private fun slot(index: Long): Duration = outputSlotTime(index, FrameRate.of(RATE))

  private companion object {
    const val RATE = 30
  }
}
