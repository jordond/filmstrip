package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class FfmpegTempoFirstFrameMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a constant tempo of 32 exports whatever sample the trim cuts the first frame at`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val failures = mutableListOf<String>()
      CUTS.forEach { start ->
        val clip = Clip(source(), trim = TimeRange.of(start, start + WINDOW), speed = ClipSpeed.Constant(32.0))
        exportOf(clip)?.let { failures += "constant at $start: $it" }
      }
      check(failures.isEmpty()) { failures.joinToString("\n") }
    }

  @Test
  fun `a stepped tempo reaching 32 exports whatever sample a step is cut at`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val failures = mutableListOf<String>()
      CUTS.forEach { start ->
        RAMPS.forEach { (from, to) ->
          val speed = ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, from), SpeedPoint(1.seconds, to)))
          val clip = Clip(source(), trim = TimeRange.of(start, start + WINDOW), speed = speed)
          exportOf(clip)?.let { failures += "ramp $from to $to at $start: $it" }
        }
      }
      check(failures.isEmpty()) { failures.joinToString("\n") }
    }

  private fun source() = MediaSource.ofPath(fixture.hdr.absolutePath)

  private suspend fun exportOf(clip: Clip): String? {
    val output = File.createTempFile("filmstrip-tempo-first", ".mp4").also { it.delete() }
    try {
      val finished =
        fixture.filmstrip
          .export(Composition(listOf(Track(listOf(clip)))), ExportSpec(), MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      return (finished as? ExportStatus.Failure)?.error?.message ?: run {
        finished.shouldBeInstanceOf<ExportStatus.Success>()
        null
      }
    } finally {
      output.delete()
    }
  }

  private companion object {
    val TIMEOUT = 10.minutes
    val WINDOW = 800.milliseconds
    val CUTS =
      listOf(1.066656, 1.0666, 0.213323, 0.21332, 0.426656, 0.42665, 0.639989, 0.853323).map { it.seconds }
    val RAMPS = listOf(8.0 to 32.0, 32.0 to 8.0, 32.0 to 32.0, 16.0 to 32.0)
  }
}
