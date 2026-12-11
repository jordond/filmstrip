package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.media3.internal.preview.Media3Readback
import dev.jordond.filmstrip.media3.internal.preview.Media3Span
import io.kotest.matchers.collections.shouldContainExactly
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ReadbackPositionsTest {
  private val span =
    mockk<Media3Span>().also {
      every { it.positionIn(AT) } returns AT - START
      every { it.positionIn(REFERENCE) } returns REFERENCE - START
    }

  @Test
  fun `a blurred frame is read behind the one its motion is measured from`() {
    every { span.shutterReferenceOf(AT) } returns REFERENCE

    Media3Readback(span, emptyList(), emptyList()).extractorPositionsMs(AT) shouldContainExactly listOf(467L, 500L)
  }

  @Test
  fun `a sharp frame is read alone`() {
    every { span.shutterReferenceOf(AT) } returns null

    Media3Readback(span, emptyList(), emptyList()).extractorPositionsMs(AT) shouldContainExactly listOf(500L)
  }

  private companion object {
    val START = 1.seconds
    val AT = 1_500.milliseconds
    val REFERENCE = 1_467.milliseconds
  }
}
