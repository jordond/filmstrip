package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration

class BrowserExportSmokeTest {
  @Test
  fun bytesPlanAndExport() =
    runTest {
      val bytes = makeClip()
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))),
          audio = AudioSpec.Remove,
        )
      val success = exportOf(composition)

      val video = success.info.video.shouldNotBeNull()
      video.displaySize.width shouldBe 64
      video.displaySize.height shouldBe 64
      withClue("duration was ${success.info.duration}") { (success.info.duration > Duration.ZERO) shouldBe true }
    }
}
