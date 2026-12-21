package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleExportSmokeTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `exports one clip trimmed and scaled`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.ofPath(landscape)) { trim(500.milliseconds, 1_500.milliseconds) }
        }

      val output = TestScratch.directory + "filmstrip-apple-smoke-trimmed.mp4"
      val success = filmstrip.exportOrFail(composition, ExportSpec(heightPx = 240), output)

      success.info.video!!.displaySize shouldBe Size(426, 240)
      withClue("duration was ${success.info.duration}") {
        (success.info.duration in 800.milliseconds..1_300.milliseconds).shouldBeTrue()
      }
      withClue("the audio track did not survive") { success.info.audio.shouldNotBeNull() }

      NSFileManager.defaultManager.removeItemAtPath(output, error = null)
    }

  private companion object {
    val TIMEOUT = 2.seconds * 60
  }
}
