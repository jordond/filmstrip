package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegExportEngine
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.process.PACKET_DROP_FILTER
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessRunner
import dev.jordond.filmstrip.transform.internal.RESOLUTION_LADDER
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class CapabilityCeilingTest {
  private val directory = Files.createTempDirectory("filmstrip-capability-ceiling").toFile()
  private val running = File(directory, "running")
  private val overlapped = File(directory, "overlapped")
  private val top = RESOLUTION_LADDER.first()
  private val runtime =
    FfmpegRuntime.unshared(
      FfmpegConfig(executablePath = ffmpeg().path, probePath = script("ffprobe", "exit 1").path),
      deadline = { DEADLINE },
      runner = ProcessRunner(GRACE),
    )
  private val engine = FfmpegExportEngine(ComponentRegistry.Builder().build(), runtime)

  @AfterTest
  fun clean() {
    directory.deleteRecursively()
  }

  @Test
  fun `no two encoders encode a ceiling rung at once`() =
    runTest(timeout = TEST_TIMEOUT) {
      val capabilities = engine.capabilities().shouldBeInstanceOf<CapabilitiesResult.Success>().capabilities

      capabilities.video.map { it.encoderName } shouldContainExactlyInAnyOrder ENCODERS
      capabilities.video.forEach { it.maxSize shouldBe top }
      overlapped.exists().shouldBeFalse()
    }

  private fun ffmpeg(): File =
    script(
      "ffmpeg",
      "case \"$*\" in " +
        "*lavfi*${top.width}x${top.height}*) touch '${running.path}'.$$; " +
        "[ \"$(ls '${directory.path}' | grep -c '^running')\" -gt 1 ] && touch '${overlapped.path}'; " +
        "sleep 0.3; rm -f '${running.path}'.$$; exit 0 ;; " +
        "*lavfi*) exit 0 ;; " +
        "*-bsfs*) printf '%s\\n' 'Bitstream filters:' '$PACKET_DROP_FILTER' ;; " +
        "*-encoders*) printf '%s\\n' 'Encoders:' ' ------' $ENCODER_LINES ;; " +
        "*-version*) printf '%s\\n' 'ffmpeg version 8.0.1 Copyright (c) 2000-2025 the FFmpeg developers' ;; esac",
    )

  private fun script(
    name: String,
    body: String,
  ): File =
    File(directory, name).apply {
      writeText("#!/bin/sh\n$body\n")
      setExecutable(true)
    }

  private companion object {
    val ENCODERS = listOf("libx264", "libx265", "libsvtav1")
    val ENCODER_LINES = ENCODERS.joinToString(" ") { "' V....D $it video'" }
    val DEADLINE = 10.seconds
    val GRACE = 1.seconds
    val TEST_TIMEOUT = 30.seconds
  }
}
