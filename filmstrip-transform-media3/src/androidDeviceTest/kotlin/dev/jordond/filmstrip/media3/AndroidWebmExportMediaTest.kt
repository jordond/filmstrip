package dev.jordond.filmstrip.media3

import android.os.Build
import androidx.media3.common.MimeTypes
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.transform.internal.encode.OPUS_SAMPLE_RATE
import dev.jordond.filmstrip.transform.internal.encode.audioBlockFrames
import dev.jordond.filmstrip.transform.internal.videoSlotsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidWebmExportMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun vp9AndOpusAskedForWebmWriteWebmWithBothCodecsOnTheSlotGrid() =
    runTest(timeout = TIMEOUT) {
      assumeVp9Encoder()
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val plan =
        probe.plan(
          threeSeconds(),
          ExportSpec(videoCodec = VideoCodec.Vp9, audioCodec = AudioCodec.Opus, container = Container.WebM),
        )
      plan.output.container shouldBe Container.WebM

      val written = probe.export(plan)

      containerMimeOf(written) shouldBe MIME_WEBM
      trackMimesOf(written) shouldContainExactlyInAnyOrder listOf(MimeTypes.VIDEO_VP9, MimeTypes.AUDIO_OPUS)
      assertVideoOnTheGrid(plan, written)
      assertDuration(plan, written)
    }

  @Test
  fun vp8WithNoContainerAskedWritesWebmWithOpusPicked() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val plan = probe.plan(threeSeconds(), ExportSpec(videoCodec = VideoCodec.Vp8))
      plan.output.container shouldBe Container.WebM
      plan.output.audioCodec shouldBe AudioCodec.Opus

      val written = probe.export(plan)

      containerMimeOf(written) shouldBe MIME_WEBM
      trackMimesOf(written) shouldContainExactlyInAnyOrder listOf(MimeTypes.VIDEO_VP8, MimeTypes.AUDIO_OPUS)
      assertVideoOnTheGrid(plan, written)
    }

  @Test
  fun vp8WithNoContainerAskedBelowApi29WritesWebmAndDropsTheAudio() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("an Opus encoder exists from API 29", Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
      val plan = probe.plan(threeSeconds(), ExportSpec(videoCodec = VideoCodec.Vp8))
      plan.output.container shouldBe Container.WebM

      val finished = probe.finish(plan)
      val written = File(finished.output.shouldBeInstanceOf<MediaOutput.File>().path)

      trackMimesOf(written) shouldBe listOf(MimeTypes.VIDEO_VP8)
      finished.adjustments.map { it.kind } shouldContain AdjustmentKind.AudioDropped
    }

  @Test
  fun anOpusOnlyExportAskedForWebmWritesAudioAlone() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val audioOnly = threeSeconds().withAudio(AudioSpec.AudioOnly)
      val plan = probe.plan(audioOnly, ExportSpec(audioCodec = AudioCodec.Opus, container = Container.WebM))

      val written = probe.export(plan)

      containerMimeOf(written) shouldBe MIME_WEBM
      trackMimesOf(written) shouldBe listOf(MimeTypes.AUDIO_OPUS)
    }

  @Test
  fun aRotatedSourceAskedForWebmIsDrawnUprightWithNoRotationWritten() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(ROTATED)
      val turned =
        probe
          .infoOf(source)
          .video
          .shouldNotBeNull()
          .rotationDegrees
      withClue("the fixture arrived without its rotation") { (turned != 0) shouldBe true }
      val composition = Composition(listOf(Track(listOf(Clip(source)))))
      val spec = ExportSpec(videoCodec = VideoCodec.Vp9, container = Container.WebM, heightPx = 240)
      val plan = probe.plan(composition, spec)

      val written = probe.infoOf(MediaSource.ofPath(probe.export(plan).path)).video.shouldNotBeNull()

      withClue("display ${written.displaySize}, coded ${written.codedSize}") {
        written.rotationDegrees shouldBe 0
        (written.displaySize.height > written.displaySize.width) shouldBe true
      }
    }

  @Test
  fun vp9InWebmWritesTheSharedKeyFrameSpacing() =
    runTest(timeout = TIMEOUT) {
      val plan =
        probe.plan(threeSeconds(), ExportSpec(videoCodec = VideoCodec.Vp9, container = Container.WebM))
      val spacing = plan.output.keyFrameSpacing.shouldNotBeNull()

      val gaps = syncGapsOf(packetsOf(probe.export(plan), VIDEO))

      withClue("sync gaps $gaps, planned every $spacing frames") { gaps.max() shouldBe spacing }
    }

  @Test
  fun theOpusAudioStartsWithinTheWrittenPreSkipOfTheSource() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val source = probe.fixtureFile(CLICK)
      val plan =
        probe.plan(
          Composition(listOf(Track(listOf(Clip(MediaSource.ofPath(source.path)))))),
          ExportSpec(audioCodec = AudioCodec.Opus, container = Container.WebM, videoCodec = VideoCodec.Vp9),
        )
      val written = probe.export(plan)

      val before = decodeAudio(source)
      val after = decodeAudio(written)
      val was = before.samples.indices.maxBy { abs(before.samples[it]) } * OPUS_SAMPLE_RATE.toLong() / before.sampleRate
      val now =
        after.samples.indices
          .maxBy { abs(after.samples[it]) }
          .toLong()
      val lead = was - now
      val preSkip = opusPreSkipOf(written)
      val block = checkNotNull(audioBlockFrames(AudioCodec.Opus, OPUS_SAMPLE_RATE))

      withClue("the click sat at $was and moved to $now with a pre-skip of $preSkip, one block is $block") {
        preSkip shouldBe 0
        lead.shouldBeInRange(-block..block)
      }
    }

  private fun assertVideoOnTheGrid(
    plan: ExportPlan,
    written: File,
  ) {
    val rate = plan.output.frameRate
    val slots = videoSlotsOf(plan.duration, rate)
    val times = packetsOf(written, VIDEO).timesUs
    withClue("the file carries ${times.size} frames for $slots slots") { times.size.toLong() shouldBe slots }
    val last = times.max().microseconds
    val expected = outputSlotTime(slots - 1, rate)
    withClue("the last frame sits at $last, the grid puts it at $expected") {
      (last - expected).absoluteValue shouldBeLessThanOrEqualTo WEBM_TICK
    }
  }

  private suspend fun assertDuration(
    plan: ExportPlan,
    written: File,
  ) {
    val rate = plan.output.frameRate
    val gridEnd = outputSlotTime(videoSlotsOf(plan.duration, rate), rate)
    val audio = packetsOf(written, "audio/").timesUs
    val block = checkNotNull(audioBlockFrames(AudioCodec.Opus, OPUS_SAMPLE_RATE))
    val tolerance = (block * 1_000L / OPUS_SAMPLE_RATE).milliseconds
    val expected = maxOf(gridEnd, audio.max().microseconds + tolerance)
    val probed = probe.infoOf(MediaSource.ofPath(written.path)).duration
    withClue("the file reads $probed against a plan of $expected") {
      (probed - expected).absoluteValue shouldBeLessThanOrEqualTo tolerance
    }
  }

  private fun threeSeconds(): Composition =
    Composition(
      listOf(Track(listOf(Clip(probe.fixture(LONG_CLIP), trim = TimeRange.of(Duration.ZERO, 3.seconds))))),
    )

  private companion object {
    const val LONG_CLIP = "android_export_long.mp4"
    const val ROTATED = "android_export_rotated.mp4"
    const val CLICK = "android_click.mp4"
    const val MIME_WEBM = "video/webm"
    const val VIDEO = "video/"
    val WEBM_TICK = 1.milliseconds
  }
}
