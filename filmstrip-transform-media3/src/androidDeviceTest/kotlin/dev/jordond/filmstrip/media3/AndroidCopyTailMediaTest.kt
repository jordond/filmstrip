package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidCopyTailMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aCopyKeepsTheLengthOfASourcesLongLastFrame() =
    runTest(timeout = TIMEOUT) {
      val short = File(probe.context.cacheDir, SHORT_COPY_SOURCE)
      writePictureEndingInsideItsLastFrame(probe.fixtureFile(CLIP), short, LAST_FRAME_LASTS)
      val source = MediaSource.ofPath(short.path)
      val plan = probe.plan(Composition(listOf(Track(listOf(Clip(source))))), ExportSpec())
      withClue("an untouched source is meant to copy, blocked by ${plan.copyBlockedBy}") {
        plan.path shouldBe ExportPath.Copy
      }

      val copy = probe.export(plan)

      withClue("the copy's track length against the source's") {
        videoTrackLength(copy) shouldBe videoTrackLength(short)
      }
      withClue("the copy's sample times against the source's") {
        videoSampleTimes(copy) shouldBe videoSampleTimes(short)
      }
    }

  @Test
  fun aSnappedCopyOfJustTheLastFrameKeepsItsLength() =
    runTest(timeout = TIMEOUT) {
      val short = File(probe.context.cacheDir, SHORT_COPY_SOURCE)
      val lastFrame = writePictureEndingInsideItsLastFrame(probe.fixtureFile(CLIP), short, LAST_FRAME_LASTS)
      val clip =
        Clip(
          MediaSource.ofPath(short.path),
          trim = TimeRange.of(lastFrame, lastFrame + LAST_FRAME_LASTS),
          snapWithin = 1.seconds,
        )
      val plan = probe.plan(Composition(listOf(Track(listOf(clip)))), ExportSpec())
      withClue("a snapped trim on an untouched source is meant to copy, blocked by ${plan.copyBlockedBy}") {
        plan.path shouldBe ExportPath.Copy
      }

      val copy = probe.export(plan)

      videoTrackLength(copy) shouldBe LAST_FRAME_LASTS
    }

  @Test
  fun aSnappedCopyStartingInsideTheLastFrameKeepsItsLength() =
    runTest(timeout = TIMEOUT) {
      val short = File(probe.context.cacheDir, SHORT_COPY_SOURCE)
      val lastFrame = writePictureEndingInsideItsLastFrame(probe.fixtureFile(CLIP), short, LAST_FRAME_LASTS)
      val clip =
        Clip(
          MediaSource.ofPath(short.path),
          trim = TimeRange.of(lastFrame + INSIDE_LAST_FRAME, lastFrame + LAST_FRAME_LASTS),
          snapWithin = 1.seconds,
        )
      val plan = probe.plan(Composition(listOf(Track(listOf(clip)))), ExportSpec())
      withClue("a snapped trim on an untouched source is meant to copy, blocked by ${plan.copyBlockedBy}") {
        plan.path shouldBe ExportPath.Copy
      }

      val copy = probe.export(plan)

      videoTrackLength(copy) shouldBe LAST_FRAME_LASTS
    }

  @Test
  fun aCopyOfASourceDeclaringALengthShorterThanItsSamplesKeepsEverySample() =
    runTest(timeout = TIMEOUT) {
      val short = File(probe.context.cacheDir, SHORT_COPY_SOURCE)
      val declaring = File(probe.context.cacheDir, SHORT_DECLARED_SOURCE)
      writePictureEndingInsideItsLastFrame(probe.fixtureFile(CLIP), short, LAST_FRAME_LASTS)
      short.copyTo(declaring, overwrite = true)
      declareTrackLength(declaring, DECLARED_MS)
      val plan = probe.plan(Composition(listOf(Track(listOf(Clip(MediaSource.ofPath(declaring.path)))))), ExportSpec())
      withClue("an untouched source is meant to copy, blocked by ${plan.copyBlockedBy}") {
        plan.path shouldBe ExportPath.Copy
      }

      val copy = probe.export(plan)

      videoSampleTimes(copy) shouldBe videoSampleTimes(declaring)
    }

  private fun declareTrackLength(
    file: File,
    millis: Int,
  ) {
    val bytes = file.readBytes()
    val movieScale = boxesOf(bytes, "mvhd").single().let { (at, wide) -> timescaleOf(bytes, at, wide) }
    for ((at, wide) in boxesOf(bytes, "tkhd")) {
      val value = millis.toLong() * movieScale / 1000
      if (wide) writeLong(bytes, at + 32, value) else writeInt(bytes, at + 24, value)
    }
    for ((at, wide) in boxesOf(bytes, "mdhd")) {
      val value = millis.toLong() * timescaleOf(bytes, at, wide) / 1000
      if (wide) writeLong(bytes, at + 32, value) else writeInt(bytes, at + 20, value)
    }
    file.writeBytes(bytes)
  }

  private fun boxesOf(
    bytes: ByteArray,
    type: String,
  ): List<Pair<Int, Boolean>> {
    val tag = type.toByteArray()
    return (0..bytes.size - 5)
      .filter { at -> tag.indices.all { bytes[at + it] == tag[it] } }
      .map { at -> at to (bytes[at + 4].toInt() == 1) }
  }

  private fun timescaleOf(
    bytes: ByteArray,
    at: Int,
    wide: Boolean,
  ): Long = readInt(bytes, if (wide) at + 24 else at + 16)

  private fun readInt(
    bytes: ByteArray,
    at: Int,
  ): Long = (0 until 4).fold(0L) { total, i -> (total shl 8) or (bytes[at + i].toLong() and 0xFF) }

  private fun writeInt(
    bytes: ByteArray,
    at: Int,
    value: Long,
  ) {
    for (i in 0 until 4) bytes[at + i] = (value shr (8 * (3 - i))).toByte()
  }

  private fun writeLong(
    bytes: ByteArray,
    at: Int,
    value: Long,
  ) {
    for (i in 0 until 8) bytes[at + i] = (value shr (8 * (7 - i))).toByte()
  }

  private companion object {
    const val SHORT_DECLARED_SOURCE = "android_copy_tail_declared.mp4"
    const val DECLARED_MS = 100
    val INSIDE_LAST_FRAME = 20.milliseconds
    const val SHORT_COPY_SOURCE = "android_copy_tail_source.mp4"

    val LAST_FRAME_LASTS = 50.milliseconds + 111.microseconds
  }
}
