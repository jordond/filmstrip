package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class BrowserCopyContainerMediaTest {
  @Test
  fun vp9WithOpusIsCopiedIntoAskedWebm() =
    runTest {
      val bytes = makeCopySource(Container.Mp4, videoCodec = "vp9", audioCodec = "opus")

      val output = copiedOf(bytes, ExportSpec(container = Container.WebM))

      containerMimeOf(output) shouldBe WEBM
      assertPacketsMatch(bytes, output)
    }

  @Test
  fun h264WithAacIsCopiedIntoAskedMov() =
    runTest {
      val bytes = makeCopySource(Container.Mp4, videoCodec = "avc", audioCodec = "aac", fullCodecString = H264_CODEC)

      val output = copiedOf(bytes, ExportSpec(container = Container.Mov))

      containerMimeOf(output) shouldBe QUICKTIME
      assertPacketsMatch(bytes, output)
    }

  @Test
  fun h264WithAacIsCopiedIntoMp4WithNoContainerAsked() =
    runTest {
      val bytes =
        makeCopySource(Container.Mov, videoCodec = "avc", audioCodec = "aac", fullCodecString = H264_CODEC)

      val output = copiedOf(bytes, ExportSpec())

      containerMimeOf(output) shouldBe MP4
      assertPacketsMatch(bytes, output)
    }

  @Test
  fun vp8WithOpusIsCopiedIntoWebmWithNoContainerAsked() =
    runTest {
      val bytes = makeCopySource(Container.Mp4, videoCodec = "vp8", audioCodec = "opus")

      val output = copiedOf(bytes, ExportSpec())

      containerMimeOf(output) shouldBe WEBM
      assertPacketsMatch(bytes, output)
    }

  private suspend fun copiedOf(
    bytes: ByteArray,
    spec: ExportSpec,
  ): MediaSource {
    val composition =
      Composition(tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))), audio = AudioSpec.Keep)
    return outputOf(exportOf(composition, MediaSink.Uri(""), spec))
  }

  private suspend fun assertPacketsMatch(
    bytes: ByteArray,
    output: MediaSource,
  ) {
    val source = readEncodedVideoPackets(MediaSource.ofBytes(bytes))
    val copied = readEncodedVideoPackets(output)

    withClue("the copy carried a different packet count") { copied.size shouldBe source.size }
    source.zip(copied).forEachIndexed { index, (expected, actual) ->
      withClue(
        "packet $index differed between the source and the copy",
      ) { expected.contentEquals(actual) shouldBe true }
    }
  }

  private companion object {
    const val MP4 = "video/mp4"
    const val QUICKTIME = "video/quicktime"
    const val WEBM = "video/webm"
    const val H264_CODEC = "avc1.42001F"
  }
}
