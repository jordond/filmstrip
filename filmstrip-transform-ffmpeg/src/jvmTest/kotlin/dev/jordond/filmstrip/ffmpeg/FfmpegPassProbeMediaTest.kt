package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassStream
import dev.jordond.filmstrip.ffmpeg.internal.probe.SourceStart
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What a pass listing proves about real files, and what it costs.
 *
 * A window in the middle of an MP4 lands on a key frame and is cut at both ends. A transport stream's seek does not
 * land, so its pass opens at the file's start.
 */
class FfmpegPassProbeMediaTest {
  private val fixture = FfmpegExportFixture()
  private val transport = File(fixture.fixtures, "three_audio_ts.ts")

  @Test
  fun `a window in an mp4 lands and is cut just past its end`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val runtime = FfmpegRuntime.unshared(FfmpegConfig())
      val toolchain = runtime.toolchainOrFail()
      val start = runtime.startOf(toolchain, fixture.long.path)
      val effective = start.effectiveStart(readsVideo = true, audioOrdinal = null)

      val read = runtime.passOf(toolchain, fixture.long.path, start, effective, REL_IN)

      read.inpoint shouldBe effective + REL_IN
      read.origin shouldBe REL_IN
      val outpoint = read.outpoint.shouldNotBeNull()
      outpoint shouldBeGreaterThan effective + END - DECODE_LEAD
      outpoint shouldBeLessThan effective + END + 1.seconds
      runtime.passProbeSpawns shouldBe 1

      runtime.passOf(toolchain, fixture.long.path, start, effective, REL_IN)
      runtime.passProbeSpawns shouldBe 1
    }

  // The sound's listing is its own, so the picture's window over the same file spawns once more.
  @Test
  fun `a sound in an mp4 lands and is cut just past its last packet under the end`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val runtime = FfmpegRuntime.unshared(FfmpegConfig())
      val toolchain = runtime.toolchainOrFail()
      val start = runtime.startOf(toolchain, fixture.long.path)
      val effective = start.effectiveStart(readsVideo = true, audioOrdinal = 0)
      val sound = PassStream.Sound(start.audio.first().index)

      val read = runtime.passOf(toolchain, fixture.long.path, start, effective, REL_IN, stream = sound)

      read.inpoint shouldBe effective + REL_IN
      read.origin shouldBe REL_IN
      read.pictureEnd shouldBe null
      val outpoint = read.outpoint.shouldNotBeNull()
      outpoint shouldBeGreaterThan effective + END - AUDIO_FRAME
      outpoint shouldBeLessThan effective + END
      runtime.passProbeSpawns shouldBe 1

      runtime.passOf(toolchain, fixture.long.path, start, effective, REL_IN)
      runtime.passProbeSpawns shouldBe 2
    }

  @Test
  fun `a transport stream's seek does not land and its pass opens at the file's start`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val runtime = FfmpegRuntime.unshared(FfmpegConfig())
      val toolchain = runtime.toolchainOrFail()
      val start = runtime.startOf(toolchain, transport.path)
      val effective = start.effectiveStart(readsVideo = true, audioOrdinal = null)

      start.isDiscontinuous shouldBe true
      val read = runtime.passOf(toolchain, transport.path, start, effective, TRANSPORT_REL_IN, TRANSPORT_END)

      read.inpoint shouldBe null
      read.origin shouldBe start.format - effective
      val outpoint = read.outpoint.shouldNotBeNull()
      outpoint shouldBeGreaterThan effective + TRANSPORT_END - DECODE_LEAD
      runtime.passProbeSpawns shouldBe 2
    }

  private suspend fun FfmpegRuntime.toolchainOrFail(): Toolchain =
    toolchain().shouldBeInstanceOf<ToolchainResult.Available>().toolchain

  private suspend fun FfmpegRuntime.startOf(
    toolchain: Toolchain,
    path: String,
  ): SourceStart =
    sourceStart(toolchain, path).shouldBeInstanceOf<ProbeAnswer.Answered<SourceStart?>>().value.shouldNotBeNull()

  private suspend fun FfmpegRuntime.passOf(
    toolchain: Toolchain,
    path: String,
    start: SourceStart,
    effective: Duration,
    relIn: Duration,
    end: Duration = END,
    stream: PassStream = PassStream.Picture,
  ): PassRead =
    passRead(toolchain, path, start, effective, relIn, relIn + OPENING_PAST, end, stream)
      .shouldBeInstanceOf<ProbeAnswer.Answered<PassRead>>()
      .value

  private companion object {
    val REL_IN = 4.seconds
    val OPENING_PAST = 500.milliseconds
    val END = 6.seconds
    val TRANSPORT_REL_IN = 1.seconds
    val TRANSPORT_END = 1_800.milliseconds

    // The outpoint is a decode time, which sits a few frames under the time the same packet shows at.
    val DECODE_LEAD = 200.milliseconds

    // The longest an AAC frame runs, at 1024 samples and the lowest rate a fixture uses.
    val AUDIO_FRAME = 50.milliseconds
  }
}
