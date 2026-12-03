package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlinx.coroutines.test.runTest
import org.khronos.webgl.Int8Array
import kotlin.test.Test

class BrowserContainerMediaTest : BrowserExportCase() {
  @Test
  fun `an h264 export asked for mov writes quicktime`() =
    runTest {
      leadOf(exported(ExportSpec(videoCodec = VideoCodec.H264, container = Container.Mov))) shouldBe QUICKTIME
    }

  @Test
  fun `an h264 export asked for mp4 writes mp4`() =
    runTest {
      leadOf(exported(ExportSpec(videoCodec = VideoCodec.H264, container = Container.Mp4))) shouldBe ISO
    }

  @Test
  fun `an export asked for webm writes webm`() =
    runTest {
      leadOf(exported(ExportSpec(container = Container.WebM))) shouldBe EBML
    }

  private suspend fun exported(spec: ExportSpec): ByteArray {
    val engine = browserEngine()
    val composition = compositionOf(MediaSource.ofBytes(makeClip(frames = 12, color = Rgb.Green)))
    val plan = planWith(engine, composition, spec)
    plan.output.container shouldBe spec.container
    val output = exportWith(engine, plan).output.shouldBeInstanceOf<MediaOutput.ObjectUrl>()
    val buffer =
      window
        .fetch(output.url)
        .await()
        .arrayBuffer()
        .await()
    return Int8Array(buffer).unsafeCast<ByteArray>()
  }

  private fun leadOf(bytes: ByteArray): String =
    if (bytes[0] == 0x1A.toByte()) EBML else bytes.copyOfRange(8, 12).decodeToString()

  private companion object {
    const val QUICKTIME = "qt  "
    const val ISO = "isom"
    const val EBML = "ebml"
  }
}
