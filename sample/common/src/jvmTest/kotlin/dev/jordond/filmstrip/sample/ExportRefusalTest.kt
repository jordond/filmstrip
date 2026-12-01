package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.testing.testDeviceCapabilities
import dev.jordond.filmstrip.testing.testVideoEncoder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class ExportRefusalTest {
  private fun answered(vararg video: VideoEncoderCapability) =
    CapabilitiesResult.Success(testDeviceCapabilities(video = video.toList(), audio = emptyList()))

  @Test
  fun `a device with no video encoder is told it can preview but not export`() {
    exportRefusalOf(answered()) shouldBe "This device can't encode video, so it can preview but not export."
  }

  @Test
  fun `a device with an encoder can export`() {
    val h264 =
      testVideoEncoder(
        maxSize = Size(1920, 1080),
        maxFrameRate = null,
        isHardwareAccelerated = null,
      )

    exportRefusalOf(answered(h264)).shouldBeNull()
  }

  @Test
  fun `no answer yet refuses nothing`() {
    exportRefusalOf(null).shouldBeNull()
  }
}
