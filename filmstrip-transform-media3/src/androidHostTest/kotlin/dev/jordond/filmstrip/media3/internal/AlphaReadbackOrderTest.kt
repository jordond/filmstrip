package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.alpha.AlphaJoinHead
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class AlphaReadbackOrderTest {
  private val bounds = samplesAt(sourceRate = 30, seconds = 4)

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
  fun `a reader on a held slot asks the alpha plane before the slot is restamped`() {
    val clip = resolvedClip(30, 1.seconds, speed = 0.5, codec = "vp09", hasAlpha = true)
    val preview =
      resolvedTrack(listOf(clip), frameRate = FrameRate.of(30))
        .toMedia3PreviewOnDeviceRoute(readsOf(listOf(clip), bounds))
    val held = outputSlotTime(1, FrameRate.of(30))

    val readback = preview.readbacksAt(listOf(held), revision = 1).shouldNotBeNull().single()

    val head = readback.effects.indexOfFirst { it is AlphaJoinHead }
    (head >= 0) shouldBe true
    head shouldBeLessThan readback.effects.indexOfFirst { it is SlotRestamp }
  }
}
