package dev.jordond.filmstrip.media3

import android.os.Build
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media3.internal.Media3Driver
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class AndroidEncoderCacheTest {
  @Test
  fun twoDriversShareOneCapabilityRead() =
    runTest {
      val first =
        Media3Driver(
          prober = UNUSED_PROBER,
          components = ComponentRegistry.Builder().build(),
          routes = Media3RoutePicker.Device,
        ).capabilities()
      val second =
        Media3Driver(
          prober = UNUSED_PROBER,
          components = ComponentRegistry.Builder().build(),
          routes = Media3RoutePicker.Device,
        ).capabilities()

      withClue("each driver probed the video encoders for itself") { second.video shouldBeSameInstanceAs first.video }
      withClue("each driver probed the audio encoders for itself") { second.audio shouldBeSameInstanceAs first.audio }
    }

  @Test
  fun aDriverAsksTheDeviceOnceForWhatItReportsAndWhatItRefuses() =
    runTest {
      var asked = 0
      val driver =
        Media3Driver(
          prober = UNUSED_PROBER,
          components = ComponentRegistry.Builder().build(),
          drawsYuvTarget = { true.also { asked++ } },
          routes = Media3RoutePicker.Device,
        )

      driver.capabilities()
      val first = driver.toneMapLimit(emptyList())
      val second = driver.toneMapLimit(emptyList())

      second shouldBe first
      if (Build.VERSION.SDK_INT >=
        Build.VERSION_CODES.Q
      ) {
        withClue("the driver asked the device again") { asked shouldBe 1 }
      }
    }

  private companion object {
    val UNUSED_PROBER = MediaProber { error("the encoder probe must not read a source") }
  }
}
