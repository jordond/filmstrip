package dev.jordond.filmstrip.media3

import android.os.Build
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.PixelAspect
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.encoder.vp9CodecPrivateOf
import dev.jordond.filmstrip.media3.internal.media3WebmTrackEndOf
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

class AndroidWebmCopyMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aWebmCopiedWithNoContainerAskedGoesIntoMp4WithTheVp9ConfigBuiltFromItsFormat() =
    runTest(timeout = TIMEOUT) {
      assumeVp9Encoder()
      val source = vp9WebmSource()
      val plan = probe.plan(composition(source), ExportSpec())
      withClue("this export was meant to copy the streams across") { plan.path shouldBe ExportPath.Copy }
      plan.output.container shouldBe Container.Mp4

      val written = probe.export(plan)

      containerMimeOf(written) shouldBe MIME_MP4
      trackMimesOf(written) shouldContain MimeTypes.VIDEO_VP9
      val video = probe.infoOf(MediaSource.ofPath(written.path)).video.shouldNotBeNull()
      val expected =
        vp9CodecPrivateOf(
          Format
            .Builder()
            .setSampleMimeType(MimeTypes.VIDEO_VP9)
            .setWidth(video.codedSize.width)
            .setHeight(video.codedSize.height)
            .apply { video.frameRate?.let { setFrameRate(it.numerator.toFloat() / it.denominator) } }
            .build(),
        ).shouldNotBeNull()
      val config = vpcCOf(written)
      withClue("the vpcC payload read back ${config.toList()}, built ${expected.toList()}") {
        config.copyOfRange(0, VPCC_HEADER_AND_LEVEL).toList() shouldBe
          expected.copyOfRange(0, VPCC_HEADER_AND_LEVEL).toList()
        (config[VPCC_PACKED].toInt() and DEPTH_AND_CHROMA) shouldBe (expected[VPCC_PACKED].toInt() and DEPTH_AND_CHROMA)
      }
    }

  @Test
  fun aWebmCopiedIntoWebmKeepsEveryPacketOfBothTracks() =
    runTest(timeout = TIMEOUT) {
      val source = vp9WebmSource()
      val plan = probe.plan(composition(source), ExportSpec(container = Container.WebM))
      withClue("this export was meant to copy the streams across") { plan.path shouldBe ExportPath.Copy }
      plan.output.container shouldBe Container.WebM

      val written = probe.export(plan)

      containerMimeOf(written) shouldBe MIME_WEBM
      listOf(VIDEO, AUDIO).forEach { kind ->
        val before = packetsOf(source, kind)
        val after = packetsOf(written, kind)
        withClue("$kind packets ${before.packets.size} in, ${after.packets.size} out") {
          after.packets.map { it.toList() } shouldBe before.packets.map { it.toList() }
        }
      }
    }

  @Test
  fun aVideoOnlyWebmCopyEndsWithinOneSourceFrameOfThePlannedEnd() =
    runTest(timeout = TIMEOUT) {
      val source = vp9WebmSource(withAudio = false)
      val plan = probe.plan(composition(source), ExportSpec(container = Container.WebM))
      withClue("this export was meant to copy the streams across") { plan.path shouldBe ExportPath.Copy }

      val times = packetsOf(probe.export(plan), VIDEO).timesUs
      val frame = (times[1] - times[0]).microseconds
      val end = media3WebmTrackEndOf(times).shouldNotBeNull().microseconds

      withClue("the copy ends at $end, the plan at ${plan.duration}") {
        (end - plan.duration).absoluteValue shouldBeLessThanOrEqualTo frame
      }
    }

  @Test
  fun aVideoAndAudioWebmCopyReportsHowMuchSoonerItsVideoEndsThanThePlan() =
    runTest(timeout = TIMEOUT) {
      val source = vp9WebmSource()
      val plan = probe.plan(composition(source), ExportSpec(container = Container.WebM))
      withClue("this export was meant to copy the streams across") { plan.path shouldBe ExportPath.Copy }

      val finished = probe.finish(plan)

      val written = File(finished.output.shouldBeInstanceOf<MediaOutput.File>().path)
      val times = packetsOf(written, VIDEO).timesUs
      val end = media3WebmTrackEndOf(times).shouldNotBeNull()
      val shortBy = plan.duration.inWholeMicroseconds - end
      val frame = times[times.lastIndex] - times[times.lastIndex - 1]
      val report = finished.adjustments.filter { it.kind == AdjustmentKind.EndShortened }
      withClue("the video ends at $end of a plan of ${plan.duration}, a frame is $frame, reported $report") {
        shortBy shouldBeGreaterThan 0L
        shortBy shouldBeLessThanOrEqual MEASURED_FRAMES_SHORT * frame
        report.single().resolved shouldBe "video to ${end.microseconds}"
      }
    }

  @Test
  fun aWebmCopiedIntoWebmKeepsItsMatroskaCodecPrivate() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val square = File(probe.fixtureFile(ANAMORPHIC_WEBM).parentFile, "square_matroska.webm")
      try {
        squarePixelWebmOf(probe.fixtureFile(ANAMORPHIC_WEBM), square)
        val before = webmCodecPrivateOf(square).shouldNotBeNull()
        val plan = probe.plan(composition(square), ExportSpec(container = Container.WebM))
        withClue("this export was meant to copy the streams across") { plan.path shouldBe ExportPath.Copy }

        val after = webmCodecPrivateOf(probe.export(plan))

        withClue("the source held ${before.toList()}, the copy ${after?.toList()}") {
          before.take(VPCC_HEADER.size) shouldNotBe VPCC_HEADER
          after.shouldNotBeNull().toList() shouldBe before.toList()
        }
      } finally {
        square.delete()
      }
    }

  @Test
  fun aVp9WebmExportWritesNoVpcCAsItsCodecPrivate() =
    runTest(timeout = TIMEOUT) {
      val written = vp9WebmSource(withAudio = false)

      val config = webmCodecPrivateOf(written)

      withClue("the CodecPrivate of an exported WebM reads ${config?.toList()}") {
        (config?.take(VPCC_HEADER.size) ?: emptyList()) shouldNotBe VPCC_HEADER
      }
    }

  @Test
  fun anMp4Vp9CopiedIntoWebmCarriesTheMatroskaFormOfItsConfig() =
    runTest(timeout = TIMEOUT) {
      assumeVp9Encoder()
      val clip = Clip(probe.fixture(LONG_CLIP), trim = TimeRange.of(Duration.ZERO, 3.seconds))
      val silent = Composition(listOf(Track(listOf(clip)))).withAudio(AudioSpec.Remove)
      val mp4 = probe.export(probe.plan(silent, ExportSpec(videoCodec = VideoCodec.Vp9, container = Container.Mp4)))
      val plan = probe.plan(composition(mp4), ExportSpec(container = Container.WebM))
      withClue("this export was meant to copy the stream across") { plan.path shouldBe ExportPath.Copy }

      val config = webmCodecPrivateOf(probe.export(plan))

      withClue("the CodecPrivate of the copy reads ${config?.toList()}") {
        config.shouldNotBeNull().take(MATROSKA_PROFILE_FIELD.size) shouldBe MATROSKA_PROFILE_FIELD
      }
    }

  @Test
  fun aNonSquareWebmAskedForWebmIsEncodedAndKeepsItsPictureAspect() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val source = probe.fixture(ANAMORPHIC_WEBM)
      val sourceVideo = probe.infoOf(source).video.shouldNotBeNull()
      sourceVideo.pixelAspectRatio shouldBe PixelAspect(4, 3).ratio
      val plan = probe.plan(composition(source), ExportSpec(container = Container.WebM))

      plan.path shouldBe ExportPath.Transcode
      plan.copyBlockedBy shouldContain CopyBlocker.MuxerRefusesSource
      val video = probe.infoOf(MediaSource.ofPath(probe.export(plan).path)).video.shouldNotBeNull()

      withClue("the written picture reads ${video.codedSize} at ${video.pixelAspectRatio}") {
        video.pixelAspectRatio shouldBe 1f
        video.displaySize shouldBe sourceVideo.displaySize
      }
    }

  @Test
  fun aTurnedMp4AskedForWebmIsNotCopiedAndComesOutUpright() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(ROTATED)
      val plan = probe.plan(composition(source), ExportSpec(container = Container.WebM, videoCodec = VideoCodec.Vp9))

      plan.path shouldBe ExportPath.Transcode
      val written = probe.infoOf(MediaSource.ofPath(probe.export(plan).path)).video.shouldNotBeNull()
      written.rotationDegrees shouldBe 0
    }

  @Test
  fun aTurnedMp4WithWebmAskedNamesTheMuxerAsTheCopyBlocker() =
    runTest(timeout = TIMEOUT) {
      val plan = probe.plan(composition(probe.fixture(ROTATED)), ExportSpec(container = Container.WebM))

      plan.copyBlockedBy shouldContain CopyBlocker.MuxerRefusesSource
    }

  private suspend fun vp9WebmSource(withAudio: Boolean = true): File {
    assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
    val clip = Clip(probe.fixture(LONG_CLIP), trim = TimeRange.of(Duration.ZERO, 3.seconds))
    val composition = Composition(listOf(Track(listOf(clip))))
    val plan =
      if (withAudio) {
        probe.plan(
          composition,
          ExportSpec(videoCodec = VideoCodec.Vp9, audioCodec = AudioCodec.Opus, container = Container.WebM),
        )
      } else {
        probe.plan(
          composition.withAudio(AudioSpec.Remove),
          ExportSpec(videoCodec = VideoCodec.Vp9, container = Container.WebM),
        )
      }
    return probe.export(plan)
  }

  private fun composition(file: File): Composition = composition(MediaSource.ofPath(file.path))

  private fun composition(source: MediaSource): Composition = Composition(listOf(Track(listOf(Clip(source)))))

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

  private companion object {
    const val LONG_CLIP = "android_export_long.mp4"
    const val ANAMORPHIC_WEBM = "android_export_anamorphic_webm.webm"
    const val MEASURED_FRAMES_SHORT = 3L
    val VPCC_HEADER = listOf<Byte>(1, 0, 0, 0)
    val MATROSKA_PROFILE_FIELD = listOf<Byte>(1, 1, 0)
    const val ROTATED = "android_export_rotated.mp4"
    const val MIME_WEBM = "video/webm"
    const val MIME_MP4 = "video/mp4"
    const val VIDEO = "video/"
    const val AUDIO = "audio/"
    const val VPCC_BYTES = 12
    const val VPCC_HEADER_AND_LEVEL = 6
    const val VPCC_PACKED = 6
    const val DEPTH_AND_CHROMA = 0xFE
  }
}
