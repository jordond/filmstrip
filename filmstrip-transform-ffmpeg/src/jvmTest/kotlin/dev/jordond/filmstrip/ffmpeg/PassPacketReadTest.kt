package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.LoopedReads
import dev.jordond.filmstrip.ffmpeg.internal.UNLISTABLE_PATH
import dev.jordond.filmstrip.ffmpeg.internal.loopedReadsOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LoopedAsk
import dev.jordond.filmstrip.ffmpeg.internal.lowering.relInOf
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassStream
import dev.jordond.filmstrip.ffmpeg.internal.probe.SourceStart
import dev.jordond.filmstrip.ffmpeg.internal.probe.passPacketCap
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Lists a pass's packets through a stand-in ffprobe, so what the runtime does with a listing is checked without a
 * source to list.
 */
class PassPacketReadTest {
  private val directory = Files.createTempDirectory("filmstrip-pass").toFile()
  private val runtime = FfmpegRuntime.unshared(FfmpegConfig())
  private val start =
    SourceStart(isDiscontinuous = false, format = Duration.ZERO, video = Duration.ZERO, audio = emptyList())

  @AfterTest
  fun clean() {
    directory.deleteRecursively()
  }

  // A listing that never ends stands in for a file carrying far more packets than its pass could. Both listings stop
  // at the cap, and a pass nothing was proven for opens at the file's start and reads to its end.
  @Test
  fun `a listing past the cap is stopped and proves nothing`() =
    runTest {
      val read = passRead(toolchain("exec yes '$KEY_PACKET'"))

      read.inpoint.shouldBeNull()
      read.outpoint.shouldBeNull()
      runtime.passProbeSpawns shouldBe 2
    }

  @Test
  fun `a listing at the cap is read whole`() =
    runTest {
      val read = passRead(toolchain("yes '$KEY_PACKET' | head -n ${passPacketCap(END)}"))

      read.inpoint shouldBe relInOf(OPENING)
      runtime.passProbeSpawns shouldBe 1
    }

  // A list is read a line at a time, so it cannot name this file and the clip is refused before a probe runs.
  @Test
  fun `a looping clip whose path holds a line break is refused`() =
    runTest {
      val source = MediaSource.of("clip.mp4")
      val ask = LoopedAsk(source, 0, null, listOf(true, true), 4.seconds, OPENING, END)

      val reads = runtime.loopedReadsOf(toolchain("exit 1"), listOf(ask)) { "/media/two\nlines.mp4" }

      reads.shouldBeInstanceOf<LoopedReads.Refused>().error shouldBe
        FilmstripError.SourceUnreadable(source.describe(), UNLISTABLE_PATH)
      runtime.passProbeSpawns shouldBe 0
    }

  private suspend fun passRead(toolchain: Toolchain): PassRead =
    runtime
      .passRead(toolchain, source().path, start, Duration.ZERO, relInOf(OPENING), OPENING, END, PassStream.Picture)
      .shouldBeInstanceOf<ProbeAnswer.Answered<*>>()
      .value
      .shouldBeInstanceOf<PassRead>()

  private fun source(): File = File(directory, "source.mp4").apply { writeText("source") }

  // A toolchain whose ffprobe runs [body] whatever it is asked.
  private fun toolchain(body: String): Toolchain {
    val ffprobe =
      File(directory, "ffprobe").apply {
        writeText("#!/bin/sh\n$body\n")
        setExecutable(true)
      }
    return Toolchain(
      ffmpeg = "/nonexistent/ffmpeg",
      ffprobe = ffprobe.path,
      version = FfmpegVersion("ffmpeg version 9.0.1", 9, 0),
      filters = emptySet(),
      encoders = emptySet(),
    )
  }

  private companion object {
    val OPENING = 1_200.milliseconds
    val END = 2.seconds

    // A key picture packet showing at the pass's opening on the list's clock.
    const val KEY_PACKET = "video,0,0.2,0.2,0.04,K__"
  }
}
