package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegExportEngine
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.preview.syncNeighbours
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.answer
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.KeyAsk
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SyncNeighboursMediaTest {
  private val fixture = FfmpegExportFixture()
  private val runtime = FfmpegRuntime.unshared(FfmpegConfig())
  private val engine = FfmpegExportEngine(Filmstrip { ffmpegBackend() }.components(), runtime)

  @Test
  fun `the neighbours hold the sync sample the export probe finds`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.long.isFile) return@runTest
      val source = MediaSource.ofPath(fixture.long.absolutePath)
      val toolchain = (runtime.toolchain().shouldBeInstanceOf<ToolchainResult.Available>()).toolchain

      listOf(1.4.seconds, 5.5.seconds, 9.1.seconds).forEach { at ->
        val found = runtime.syncSampleAtOrBefore(toolchain, fixture.long.absolutePath, at).answer()
        val neighbours = engine.syncNeighbours(source, KeyAsk(at, 0.seconds, 12.seconds)).shouldNotBeNull()

        neighbours.before shouldBe found
        (neighbours.after?.let { it > at } ?: true) shouldBe true
      }
    }

  @Test
  fun `an ask inside a window already read spawns nothing`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.long.isFile) return@runTest
      val source = MediaSource.ofPath(fixture.long.absolutePath)

      engine.syncNeighbours(source, KeyAsk(5.seconds, 2.seconds, 8.seconds)).shouldNotBeNull()
      runtime.syncNeighbourSpawns shouldBe 1

      engine.syncNeighbours(source, KeyAsk(5.5.seconds, 3.seconds, 7.seconds)).shouldNotBeNull()
      engine.syncNeighbours(source, KeyAsk(2.5.seconds, 2.seconds, 3.seconds)).shouldNotBeNull()
      runtime.syncNeighbourSpawns shouldBe 1

      engine.syncNeighbours(source, KeyAsk(9.seconds, 8.5.seconds, 10.seconds)).shouldNotBeNull()
      runtime.syncNeighbourSpawns shouldBe 2
    }

  @Test
  fun `two reads that overlap answer an ask across both with no third`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.long.isFile) return@runTest
      val source = MediaSource.ofPath(fixture.long.absolutePath)

      engine.syncNeighbours(source, KeyAsk(3.seconds, 2.seconds, 4.seconds)).shouldNotBeNull()
      engine.syncNeighbours(source, KeyAsk(5.seconds, 3.5.seconds, 6.seconds)).shouldNotBeNull()
      runtime.syncNeighbourSpawns shouldBe 2

      engine.syncNeighbours(source, KeyAsk(4.seconds, 2.5.seconds, 5.5.seconds)).shouldNotBeNull()
      runtime.syncNeighbourSpawns shouldBe 2
    }

  @Test
  fun `the files remembered are bounded and the oldest is read again`() =
    runTest(timeout = TIMEOUT) {
      val clips = tinyClips(FILES_KEPT + 1) ?: return@runTest
      try {
        val sources = clips.map { MediaSource.ofPath(it.absolutePath) }
        val ask = KeyAsk(500.milliseconds, Duration.ZERO, 1.seconds)

        sources.forEach { engine.syncNeighbours(it, ask).shouldNotBeNull() }
        runtime.syncNeighbourSpawns shouldBe FILES_KEPT + 1

        engine.syncNeighbours(sources.last(), ask).shouldNotBeNull()
        runtime.syncNeighbourSpawns shouldBe FILES_KEPT + 1
        engine.syncNeighbours(sources.first(), ask).shouldNotBeNull()
        runtime.syncNeighbourSpawns shouldBe FILES_KEPT + 2
      } finally {
        clips.forEach { it.delete() }
      }
    }

  private fun tinyClips(count: Int): List<File>? {
    val first = File.createTempFile("filmstrip-tiny", ".mp4")
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-y",
        "-f",
        "lavfi",
        "-i",
        "testsrc2=size=64x64:rate=10:duration=1",
        "-c:v",
        "mpeg4",
        first.absolutePath,
      ).redirectErrorStream(true).start()
    process.inputStream.readAllBytes()
    if (process.waitFor() != 0) {
      first.delete()
      return null
    }
    return listOf(first) +
      (1 until count).map {
        File.createTempFile("filmstrip-tiny", ".mp4").also { copy ->
          first.copyTo(copy, overwrite = true)
        }
      }
  }

  @Test
  fun `an open GOP stream names keys the container flags`() =
    runTest(timeout = TIMEOUT) {
      val clip = openGopClip() ?: return@runTest
      val source = MediaSource.ofPath(clip.absolutePath)

      val neighbours = engine.syncNeighbours(source, KeyAsk(1.5.seconds, 0.seconds, 3.seconds)).shouldNotBeNull()

      neighbours.before.shouldNotBeNull() shouldBe 1.seconds
      neighbours.after.shouldNotBeNull() shouldBe 2.seconds
      clip.delete()
    }

  private fun openGopClip(): File? {
    val clip = File.createTempFile("filmstrip-open-gop", ".mp4")
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-y",
        "-f",
        "lavfi",
        "-i",
        "testsrc2=size=160x90:rate=30:duration=4",
        "-c:v",
        "libx265",
        "-x265-params",
        "keyint=30:min-keyint=30:open-gop=1:bframes=3:scenecut=0:log-level=error",
        "-pix_fmt",
        "yuv420p",
        clip.absolutePath,
      ).redirectErrorStream(true).start()
    val output = process.inputStream.readAllBytes().decodeToString()
    if (process.waitFor() != 0) {
      clip.delete()
      if (output.contains("Unknown encoder") || output.contains("libx265")) return null
      fail("making the open GOP clip failed: $output")
    }
    return clip
  }

  private companion object {
    val FILES_KEPT = FfmpegRuntime.MAX_NEIGHBOUR_FILES
  }
}
