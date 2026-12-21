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

  @Test
  fun `a frame one head waits on is not shown by another`() {
    val hidden = HiddenFrames()
    val first = Any()
    val second = Any()
    hidden.wait(first, 10L..19L)
    hidden.wait(second, 10L..29L)

    hidden.show(first, 10L)

    hidden.waits(15L) shouldBe true
    hidden.waits(25L) shouldBe true
    hidden.show(second, 30L)
    hidden.waits(25L) shouldBe true
    hidden.forget(second)
    hidden.waits(15L) shouldBe false
  }

  @Test
  fun `two frames one head waits on in a row are both kept back until each is shown`() {
    val hidden = HiddenFrames()
    val head = Any()
    hidden.wait(head, 10L..19L)
    hidden.wait(head, 40L..49L)

    hidden.waits(15L) shouldBe true
    hidden.waits(30L) shouldBe false
    hidden.waits(45L) shouldBe true

    hidden.show(head, 40L)
    hidden.waits(15L) shouldBe true
    hidden.waits(45L) shouldBe false

    hidden.show(head, 10L)
    hidden.waits(15L) shouldBe false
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
