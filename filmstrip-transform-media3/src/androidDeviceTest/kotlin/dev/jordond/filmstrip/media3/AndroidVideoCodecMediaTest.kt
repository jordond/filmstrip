package dev.jordond.filmstrip.media3

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.MimeTypes
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeFalse
import java.io.File
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class AndroidVideoCodecMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun vp9WithNoContainerAskedWritesMp4WithItsMimeAndConfigBox() =
    runTest(timeout = TIMEOUT) {
      assumeVp9Encoder()
      val plan = probe.plan(threeSeconds(), ExportSpec(videoCodec = VideoCodec.Vp9))
      withClue("this export was meant to re-encode") { plan.path shouldBe ExportPath.Transcode }
      plan.output.container shouldBe Container.Mp4

      val written = probe.export(plan)

      mimeOf(written) shouldBe MimeTypes.VIDEO_VP9
      val config = vpcCOf(written)
      withClue("the vpcC payload ${config.toList()}") {
        config.copyOfRange(0, 4).toList() shouldBe listOf<Byte>(1, 0, 0, 0)
        config[4] shouldBe 0
        ((config[6].toInt() and 0xFF) ushr BIT_DEPTH_SHIFT) shouldBe 8
      }
    }

  @Test
  fun vp9WritesTheSharedKeyFrameSpacing() =
    runTest(timeout = TIMEOUT) {
      assumeVp9Encoder()
      val plan = probe.plan(threeSeconds(), ExportSpec(videoCodec = VideoCodec.Vp9))
      val spacing = plan.output.keyFrameSpacing.shouldNotBeNull()

      val gaps = syncGapsOf(probe.export(plan))

      withClue("sync gaps $gaps, planned every $spacing frames") { gaps.max() shouldBe spacing }
    }

  @Test
  fun vp9WritesNearThePlannedBitrateOnShortAndLongerClips() {
    assumeVp9Encoder()
    writesNearThePlannedBitrate(VideoCodec.Vp9, MimeTypes.VIDEO_VP9)
  }

  @Test
  fun aVp9AskWithNoVp9EncoderFallsBackAndSaysSo() =
    runTest(timeout = TIMEOUT) {
      assumeFalse("this device lists a VP9 encoder", deviceHasVp9Encoder())

      val verdict = probe.filmstrip.plan(threeSeconds(), ExportSpec(videoCodec = VideoCodec.Vp9))

      val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
      degraded.adjustments.map { it.kind } shouldContain AdjustmentKind.CodecFallback
      degraded.plan.output.videoCodec shouldNotBe VideoCodec.Vp9
    }

  @Test
  fun vp8WritesNearThePlannedBitrateOnShortAndLongerClips() =
    writesNearThePlannedBitrate(VideoCodec.Vp8, MimeTypes.VIDEO_VP8)

  @Test
  fun vp9ReportsNoColorSpaceChange() =
    runTest(timeout = TIMEOUT) {
      assumeVp9Encoder()
      val plan = probe.plan(threeSeconds(), ExportSpec(videoCodec = VideoCodec.Vp9))

      val finished = probe.finish(plan)

      finished.adjustments.map { it.kind } shouldNotContain AdjustmentKind.ColorSpaceChanged
    }

  private fun writesNearThePlannedBitrate(
    codec: VideoCodec,
    mime: String,
  ) = runTest(timeout = TIMEOUT) {
    val figures =
      listOf(3.seconds, 6.seconds).map { length ->
        val plan = probe.plan(clipOf(length), ExportSpec(videoCodec = codec))
        val planned =
          plan.output.bitrate
            .shouldNotBeNull()
            .bitsPerSecond
        Triple(length, planned, bitrateOf(probe.export(plan), mime))
      }

    withClue("$codec (length, planned, measured): $figures") {
      figures.forEach { (_, planned, measured) ->
        measured shouldBe (planned.toDouble() plusOrMinus planned * TOLERANCE)
      }
    }
  }

  private fun threeSeconds(): Composition = clipOf(3.seconds)

  private fun clipOf(length: Duration): Composition =
    Composition(listOf(Track(listOf(Clip(probe.fixture(LONG_CLIP), trim = TimeRange.of(Duration.ZERO, length))))))

  private fun mimeOf(file: File): String {
    val extractor = MediaExtractor()
    return try {
      extractor.setDataSource(file.path)
      (0 until extractor.trackCount)
        .map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
        .first { it.startsWith("video/") }
    } finally {
      extractor.release()
    }
  }

  private fun vpcCOf(file: File): ByteArray {
    val bytes = file.readBytes()
    val at =
      (0 until bytes.size - 4).first { index ->
        "vpcC".indices.all {
          bytes[index + it] ==
            "vpcC"[it].code.toByte()
        }
      }
    return bytes.copyOfRange(at + 4, at + 4 + VPCC_BYTES)
  }

  private fun syncGapsOf(file: File): List<Int> {
    val extractor = MediaExtractorCompat()
    try {
      extractor.setDataSource(Uri.fromFile(file), 0L)
      val track =
        (0 until extractor.trackCount).first {
          extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ==
            MimeTypes.VIDEO_VP9
        }
      extractor.selectTrack(track)
      val keyFrames = mutableListOf<Int>()
      var frames = 0
      while (extractor.sampleTime >= 0) {
        if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) keyFrames += frames
        frames++
        extractor.advance()
      }
      return keyFrames.zipWithNext { a, b -> b - a }.ifEmpty { listOf(frames) }
    } finally {
      extractor.release()
    }
  }

  private fun bitrateOf(
    file: File,
    mime: String,
  ): Double {
    val extractor = MediaExtractorCompat()
    try {
      extractor.setDataSource(Uri.fromFile(file), 0L)
      val track =
        (0 until extractor.trackCount).first {
          extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == mime
        }
      val durationUs = extractor.getTrackFormat(track).getLong(MediaFormat.KEY_DURATION)
      extractor.selectTrack(track)
      val buffer = ByteBuffer.allocate(SAMPLE_BUFFER)
      var bytes = 0L
      while (true) {
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) break
        bytes += size
        extractor.advance()
      }
      return bytes * BITS_PER_BYTE / (durationUs / MICROS_PER_SECOND)
    } finally {
      extractor.release()
    }
  }

  private companion object {
    const val LONG_CLIP = "android_export_long.mp4"
    const val TOLERANCE = 0.15
    const val SAMPLE_BUFFER = 8 * 1024 * 1024
    const val BITS_PER_BYTE = 8.0
    const val MICROS_PER_SECOND = 1_000_000.0
    const val VPCC_BYTES = 12
    const val BIT_DEPTH_SHIFT = 4
  }
}
