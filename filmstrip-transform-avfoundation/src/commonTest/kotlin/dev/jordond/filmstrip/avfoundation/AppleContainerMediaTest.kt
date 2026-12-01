package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.containerExtensionOf
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The file AVAssetWriter writes follows the container the plan names, read back off its `ftyp` box, and never the
 * sink's name.
 */
@OptIn(ExperimentalForeignApi::class)
class AppleContainerMediaTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a mov export reads back as quicktime under an mp4 name`() =
    runTest(timeout = 60.seconds) {
      containerExtensionOf(exported(Container.Mov, "mov.mp4")) shouldBe "mov"
    }

  @Test
  fun `an export that asks for no container writes mp4 under a mov name`() =
    runTest(timeout = 60.seconds) {
      containerExtensionOf(exported(null, "none.mov")) shouldBe "mp4"
    }

  @Test
  fun `a webm export is refused at plan`() =
    runTest(timeout = 60.seconds) {
      val verdict =
        withContext(Dispatchers.Default) { filmstrip.plan(composition(), ExportSpec(container = Container.WebM)) }

      verdict
        .shouldBeInstanceOf<Verdict.Incapable>()
        .reasons
        .single()
        .shouldBeInstanceOf<FilmstripError.UnsupportedContainer>()
        .container shouldBe Container.WebM
    }

  private fun composition() =
    compositionOf { clip(MediaSource.of(fixture("apple_export_a.mp4"))) { trim(0.milliseconds, 1_000.milliseconds) } }

  private suspend fun exported(
    container: Container?,
    name: String,
  ): ByteArray =
    withContext(Dispatchers.Default) {
      val output = TestScratch.directory + "filmstrip-apple-container-$name"
      NSFileManager.defaultManager.removeItemAtPath(output, null)
      val statuses =
        filmstrip
          .export(composition(), ExportSpec(heightPx = 240, container = container), MediaSink.of(output))
          .toList()
      when (val finished = statuses.last()) {
        is ExportStatus.Failure -> error(finished.error.message)
        else -> finished.shouldBeInstanceOf<ExportStatus.Success>()
      }
      readBytes(output).also { NSFileManager.defaultManager.removeItemAtPath(output, null) }
    }
}
