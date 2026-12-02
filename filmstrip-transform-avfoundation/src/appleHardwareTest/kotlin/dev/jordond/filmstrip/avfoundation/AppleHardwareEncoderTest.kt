package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.test.encodesHdr
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSOperatingSystemVersion
import platform.Foundation.NSProcessInfo
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.OsFamily
import kotlin.native.Platform
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

class AppleHardwareEncoderTest {
  @OptIn(ExperimentalNativeApi::class)
  @Test
  fun `every listed video encoder is hardware`() =
    runTest(timeout = TIMEOUT) {
      val result = withContext(Dispatchers.Default) { Filmstrip { avFoundationBackend() }.capabilities() }
      val video = result.shouldBeInstanceOf<CapabilitiesResult.Success>().capabilities.video

      withClue("expected at least one video encoder") { video.isNotEmpty().shouldBeTrue() }
      if (Platform.osFamily == OsFamily.IOS && !reportsHardware()) {
        withClue(
          "VideoToolbox reports no hardware flag below iOS 17.4, so a listed encoder is unknown, not software: $video",
        ) {
          video.all { it.isHardwareAccelerated != false }.shouldBeTrue()
        }
      } else {
        withClue("VideoToolbox listed a software encoder in $video") {
          video.all { it.isHardwareAccelerated == true }.shouldBeTrue()
        }
      }
    }

  @Test
  fun `the device advertises an hdr encoder`() =
    runTest(timeout = TIMEOUT) {
      val encodesHdr = withContext(Dispatchers.Default) { Filmstrip { avFoundationBackend() }.encodesHdr() }
      withClue("the device advertises no HDR encoder") { encodesHdr.shouldBeTrue() }
    }

  @Test
  fun `imageio writes a display p3 heic`() {
    withClue("ImageIO wrote no Display P3 HEIC") { imageIoWrites("public.heic").shouldBeTrue() }
  }

  @OptIn(ExperimentalForeignApi::class)
  private fun reportsHardware(): Boolean =
    NSProcessInfo.processInfo.isOperatingSystemAtLeastVersion(
      cValue<NSOperatingSystemVersion> {
        majorVersion = HARDWARE_FLAG_MAJOR
        minorVersion = HARDWARE_FLAG_MINOR
        patchVersion = 0
      },
    )

  private companion object {
    val TIMEOUT = 5.minutes
    const val HARDWARE_FLAG_MAJOR = 17L
    const val HARDWARE_FLAG_MINOR = 4L
  }
}
