package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.withVideoCodec
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class BrowserNoDecoderCopyMediaTest {
  @Test
  fun anUntouchedHevcClipCopiesWhereTheBrowserCannotDecodeIt() =
    runTest {
      if (decodesHevc()) return@runTest
      val source = MediaSource.Uri(HEVC_FIXTURE)

      val verdict = webCodecsFilmstrip().plan(editOf(source), ExportSpec())

      verdict.shouldBeInstanceOf<Verdict.Capable>().plan.path shouldBe ExportPath.Copy
      val copied = outputOf(exportOf(editOf(source), MediaSink.Uri(""), ExportSpec()))
      val sourcePackets = readEncodedVideoPackets(source)
      val copiedPackets = readEncodedVideoPackets(copied)
      withClue("the copy carried a different packet count") { copiedPackets.size shouldBe sourcePackets.size }
      sourcePackets.zip(copiedPackets).forEachIndexed { index, (expected, actual) ->
        withClue("packet $index differed between the source and the copy") {
          expected.contentEquals(actual) shouldBe
            true
        }
      }
    }

  @Test
  fun aCropOnItIsRefusedWhereTheBrowserCannotDecodeIt() =
    runTest {
      if (decodesHevc()) return@runTest
      val source = MediaSource.ofBytes(withVideoCodec(makeClip(), HEVC_TAG), FormatHint.Mp4)
      val cropped =
        Composition(
          tracks = listOf(Track(listOf(Clip(source, effects = listOf(Crop(AspectRatio(16, 9), Fit.Crop)))))),
          audio = AudioSpec.Keep,
        )

      val verdict = webCodecsFilmstrip().plan(cropped, ExportSpec())

      verdict
        .shouldBeInstanceOf<Verdict.Incapable>()
        .reasons
        .single()
        .shouldBeInstanceOf<FilmstripError.DecoderRejectedInput>()
    }

  private suspend fun decodesHevc(): Boolean =
    BrowserProber().probe(MediaSource.Uri(HEVC_FIXTURE)) is ProbeResult.Success

  private fun editOf(source: MediaSource): Composition =
    Composition(tracks = listOf(Track(listOf(Clip(source)))), audio = AudioSpec.Keep)

  private companion object {
    const val HEVC_FIXTURE = "/base/kotlin/export_hdr.mp4"
    const val HEVC_TAG = "hvc1"
  }
}
