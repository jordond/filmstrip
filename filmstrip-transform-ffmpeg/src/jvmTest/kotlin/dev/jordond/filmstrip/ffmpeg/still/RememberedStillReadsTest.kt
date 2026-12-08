package dev.jordond.filmstrip.ffmpeg.still

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.internal.lowering.RememberedStillReads
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillAsk
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillReads
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class RememberedStillReadsTest {
  private val still = MediaSource.Image(ImageSource.ofOwnedBytes(byteArrayOf(1)), 1.seconds)

  @Test
  fun `the same asks are read once and a changed ask is read again`() =
    runTest {
      var reads = 0
      val remembered =
        RememberedStillReads {
          reads++
          StillReads.Read(emptyMap())
        }

      remembered.readFor(listOf(StillAsk(still, null)))
      remembered.readFor(listOf(StillAsk(still, null)))
      reads shouldBe 1

      remembered.readFor(listOf(StillAsk(still, Size(4, 4))))
      reads shouldBe 2
    }

  @Test
  fun `a refused read is not remembered`() =
    runTest {
      var reads = 0
      val remembered =
        RememberedStillReads {
          reads++
          StillReads.Refused(FilmstripError.SourceNotExportable("no"))
        }

      remembered.readFor(listOf(StillAsk(still, null))).shouldBeInstanceOf<StillReads.Refused>()
      remembered.readFor(listOf(StillAsk(still, null))).shouldBeInstanceOf<StillReads.Refused>()

      reads shouldBe 2
    }
}
