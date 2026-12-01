package dev.jordond.filmstrip.media3

import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.transform.internal.encode.audioBitrateRangeOf
import dev.jordond.filmstrip.transform.internal.encode.resolveAudioBitrate
import dev.jordond.filmstrip.transform.internal.encode.resolveVideoBitrate
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What a media3 export writes against the bitrate its plan settled on.
 *
 * The long fixture is scaled up to 1080p by an effect, since a spec height never upscales, so the encoder runs at a
 * size where its own default and the plan's figure sit far apart.
 */
class AndroidBitrateMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aTranscodeWritesNearTheDefaultTiersBitrate() =
    runTest(timeout = TIMEOUT) {
      val plan = probe.plan(fullHd(), ExportSpec(videoCodec = VideoCodec.H264))
      plan.output.size shouldBe Size(1920, 1080)
      val planned = plan.output.bitrate.shouldNotBeNull()
      planned shouldBe resolveVideoBitrate(VideoQuality.High, VideoCodec.H264, plan.output.size, plan.output.frameRate)

      assertNear(videoBitrateOf(probe.export(plan)), planned.bitsPerSecond)
    }

  // media3's own default for 1080p at 30 fps is about 8.7 Mbps, so a file near the preset's 4 Mbps shows the spec
  // reached the encoder.
  @Test
  fun anUploadExportWritesNearItsOwnBitrate() =
    runTest(timeout = TIMEOUT) {
      val plan = probe.plan(fullHd(), ExportSpec.Upload)
      val planned = plan.output.bitrate.shouldNotBeNull()
      planned shouldBe Bitrate.mbps(4)

      assertNear(videoBitrateOf(probe.export(plan)), planned.bitsPerSecond)
    }

  @Test
  fun aBitratePastTheEncodersCeilingIsHeldThere() =
    runTest(timeout = TIMEOUT) {
      val capabilities =
        probe.filmstrip
          .capabilities()
          .shouldBeInstanceOf<CapabilitiesResult.Success>()
          .capabilities
      val ceiling = capabilities.encoderFor(VideoCodec.H264)?.maxBitrate.shouldNotBeNull()
      val spec = ExportSpec(videoRate = VideoRate.Fixed(Bitrate.mbps(2000)), videoCodec = VideoCodec.H264)

      val verdict = probe.filmstrip.plan(fullHd(), spec)

      val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
      degraded.adjustments.map { it.kind } shouldContain AdjustmentKind.BitrateClamped
      degraded.plan.output.bitrate shouldBe ceiling
      probe.export(degraded.plan).length() shouldBeGreaterThan 0L
    }

  // Two asks far apart, so an encoder left on media3's own 128 kbps lands outside the tolerance of one of them.
  @Test
  fun anAacExportWritesNearThePlannedAudioBitrate() =
    runTest(timeout = TIMEOUT) {
      for (asked in listOf(Bitrate.kbps(96), Bitrate.kbps(256))) {
        val spec = ExportSpec(audioCodec = AudioCodec.Aac, audioBitrate = asked)
        val plan = probe.plan(sixSeconds(), spec)
        val format = plan.output.audioFormat.shouldNotBeNull()
        val planned = plan.output.audioBitrate.shouldNotBeNull()
        planned shouldBe resolveAudioBitrate(spec, AudioCodec.Aac, format, null)

        assertNear(bitrateOf(probe.export(plan), "audio/"), planned.bitsPerSecond)
      }
    }

  // MediaCodec reports each encoder's range, and every AAC encoder this device lists takes the whole shared range.
  @Test
  fun everyAacEncoderTakesTheSharedRange() {
    val encoders =
      MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
        info.isEncoder && MediaFormat.MIMETYPE_AUDIO_AAC in info.supportedTypes
      }
    encoders.isEmpty() shouldBe false
    for (info in encoders) {
      val accepted =
        info
          .getCapabilitiesForType(
            MediaFormat.MIMETYPE_AUDIO_AAC,
          ).audioCapabilities
          .shouldNotBeNull()
          .bitrateRange
      for (channels in 1..2) {
        val shared = audioBitrateRangeOf(AudioCodec.Aac, channels).shouldNotBeNull()
        withClue("${info.name} takes $accepted, the shared range on $channels channels is $shared") {
          accepted.contains(shared.first.toInt()) shouldBe true
          accepted.contains(shared.last.toInt()) shouldBe true
        }
      }
    }
  }

  // Six seconds of the long fixture, the same span the ffmpeg and AVFoundation suites measure, so the first key frame
  // weighs the same in every reading.
  private fun sixSeconds(): Composition =
    Composition(listOf(Track(listOf(Clip(probe.fixture(LONG_CLIP), trim = TimeRange.of(Duration.ZERO, 6.seconds))))))

  private fun fullHd(): Composition =
    Composition(
      listOf(
        Track(
          listOf(
            Clip(
              probe.fixture(LONG_CLIP),
              trim = TimeRange.of(Duration.ZERO, 6.seconds),
              effects = listOf(Scale(heightPx = 1080)),
            ),
          ),
        ),
      ),
    )

  private fun assertNear(
    measured: Double,
    planned: Long,
  ) {
    withClue("measured $measured bps against a planned $planned") {
      measured shouldBe (planned.toDouble() plusOrMinus planned * TOLERANCE)
    }
  }

  private fun videoBitrateOf(file: File): Double = bitrateOf(file, "video/")

  // A track's bytes over its duration, read off the samples the muxer wrote rather than any header.
  private fun bitrateOf(
    file: File,
    mimePrefix: String,
  ): Double {
    val extractor = MediaExtractorCompat()
    try {
      extractor.setDataSource(Uri.fromFile(file), 0L)
      val track =
        (0 until extractor.trackCount).first {
          extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(mimePrefix) == true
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
    // How far a measured stream may sit from the planned bitrate, as a fraction of it.
    const val TOLERANCE = 0.15
    const val LONG_CLIP = "android_export_long.mp4"
    const val SAMPLE_BUFFER = 8 * 1024 * 1024
    const val BITS_PER_BYTE = 8.0
    const val MICROS_PER_SECOND = 1_000_000.0
  }
}
