package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class FfmpegNearestSeekMeasureTest {
  @Test
  fun `twenty scrub positions on a long GOP clip, nearest against exact`() {
    val clip = longGopClip()
    val composition =
      Composition(
        tracks =
          listOf(
            Track(listOf(Clip(MediaSource.ofPath(clip.absolutePath), TimeRange.of(Duration.ZERO, LENGTH)))),
          ),
      )
    val exact = timesOf(composition, SeekAccuracy.Exact)
    val nearest = timesOf(composition, SeekAccuracy.Nearest)
    println("nearest ${nearest.summary()}")
    println("exact   ${exact.summary()}")
    nearest.median() shouldBeLessThanOrEqual exact.median()
  }

  private fun timesOf(
    composition: Composition,
    accuracy: SeekAccuracy,
  ): List<Long> {
    val times = mutableListOf<Long>()
    contractTest(timeout = 5.seconds * POSITIONS.size * 4) { scope ->
      val subject = JvmEngineUnderTest(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        POSITIONS.forEach { position ->
          val before = recorder.seekCompletions.size
          val start = TimeSource.Monotonic.markNow()
          subject.engine.seekTo(position, accuracy)
          awaitContract("the seek to $position to complete", timeout = 20.seconds) {
            recorder.seekCompletions.size > before
          }
          times += start.elapsedNow().inWholeMilliseconds
        }
      }
    }
    return times
  }

  private fun List<Long>.median(): Long = sorted()[size / 2]

  private fun List<Long>.summary(): String {
    val sorted = sorted()
    return "median ${sorted[size / 2]} ms, p90 ${sorted[size * 9 / 10]} ms, max ${sorted.last()} ms, all $sorted"
  }

  private fun longGopClip(): File {
    val clip = File.createTempFile("filmstrip-long-gop", ".mp4").also { it.deleteOnExit() }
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
        "testsrc2=size=1920x1080:rate=30:duration=30",
        "-c:v",
        "libx264",
        "-preset",
        "ultrafast",
        "-g",
        "250",
        "-keyint_min",
        "250",
        "-sc_threshold",
        "0",
        "-pix_fmt",
        "yuv420p",
        clip.absolutePath,
      ).redirectErrorStream(true).start()
    val output = process.inputStream.readAllBytes().decodeToString()
    if (process.waitFor() != 0) fail("making the long GOP clip failed: $output")
    return clip
  }

  private companion object {
    val LENGTH = 30.seconds
    val POSITIONS: List<Duration> = List(20) { (1_300 + it * 1_390).milliseconds }
  }
}
