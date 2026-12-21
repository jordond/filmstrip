package dev.jordond.filmstrip

import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class MissingExportBackendTest {
  @Test
  fun `names the artifact that actually encodes on this target`() =
    runTest {
      val result = Filmstrip().capabilities()

      val error =
        result
          .shouldBeInstanceOf<CapabilitiesResult.Failure>()
          .error
          .shouldBeInstanceOf<FilmstripError.BackendMissing>()
      error.artifact shouldBe "dev.jordond.filmstrip:filmstrip-transform-ffmpeg"
      withClue("the message did not name the call: ${error.message}") {
        ("ffmpegBackend()" in error.message).shouldBeTrue()
      }
    }
}
