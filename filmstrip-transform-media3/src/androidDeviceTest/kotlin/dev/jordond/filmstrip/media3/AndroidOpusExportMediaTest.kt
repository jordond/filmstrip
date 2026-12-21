package dev.jordond.filmstrip.media3

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import androidx.media3.common.MimeTypes
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.transform.internal.encode.OPUS_SAMPLE_RATE
import dev.jordond.filmstrip.transform.internal.encode.audioBlockFrames
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class AndroidOpusExportMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun opusNamedWritesMp4AtTheOneOpusRateWhateverTheSourceRate() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val source = probe.fixtureFile(CLICK)
      val relabelled = File(source.parentFile, "click_44100.mp4")
      try {
        remuxed(source, relabelled, listOf(AudioCopy(SOURCE_RATE)))
        val plan = probe.plan(composition(relabelled), ExportSpec(audioCodec = AudioCodec.Opus))

        plan.output.container shouldBe Container.Mp4
        plan.output.audioFormat
          .shouldNotBeNull()
          .sampleRate shouldBe OPUS_SAMPLE_RATE
        val written = probe.export(plan)

        audioFormatOf(written).getString(MediaFormat.KEY_MIME) shouldBe MimeTypes.AUDIO_OPUS
        audioFormatOf(written).getInteger(MediaFormat.KEY_SAMPLE_RATE) shouldBe OPUS_SAMPLE_RATE
        val decoded = decodeAudio(written)
        val planned = audioFramesOf(plan.duration, decoded.sampleRate)
        val block = checkNotNull(audioBlockFrames(AudioCodec.Opus, decoded.sampleRate))
        withClue("decoded ${decoded.samples.size} frames at ${decoded.sampleRate} for a plan of $planned") {
          abs(decoded.samples.size - planned) shouldBeLessThanOrEqual block
        }
      } finally {
        relabelled.delete()
      }
    }

  @Test
  fun anOpusExportIsWrittenAtThePlannedRateForSourcesInTheMiddleOfTheRange() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val source = probe.fixtureFile(CLICK)
      MIDDLE_RATES.forEach { rate ->
        val relabelled = File(source.parentFile, "click_$rate.mp4")
        try {
          remuxed(source, relabelled, listOf(AudioCopy(rate)))
          val plan = probe.plan(composition(relabelled), ExportSpec(audioCodec = AudioCodec.Opus))
          val planned =
            plan.output.audioFormat
              .shouldNotBeNull()
              .sampleRate

          val written = probe.export(plan)

          withClue("a $rate Hz source planned at $planned Hz") {
            audioFormatOf(written).getInteger(MediaFormat.KEY_SAMPLE_RATE) shouldBe planned
            decodeAudio(written).sampleRate shouldBe planned
          }
        } finally {
          relabelled.delete()
        }
      }
    }

  @Test
  fun anOpusExportRunsForThePlannedLengthWithinOneBlock() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val plan = probe.plan(composition(probe.fixtureFile(CLICK)), ExportSpec(audioCodec = AudioCodec.Opus))
      val written = decodeAudio(probe.export(plan))

      val block = checkNotNull(audioBlockFrames(AudioCodec.Opus, written.sampleRate))
      val planned = audioFramesOf(plan.duration, written.sampleRate)
      withClue("decoded ${written.samples.size} frames for a plan of $planned, one block is $block") {
        abs(written.samples.size - planned) shouldBeLessThanOrEqual block
      }
    }

  @Test
  fun anOpusExportKeepsTheLastFramesOfAClipEndingMidBlock() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val clip = Clip(probe.fixture(), TimeRange.of(Duration.ZERO, MID_BLOCK))
      val plan = probe.plan(Composition(listOf(Track(listOf(clip)))), ExportSpec(audioCodec = AudioCodec.Opus))
      val audio = decodeAudio(probe.export(plan))

      val middle = audio.amplitudeOver(plan.duration / 2, TONE_WINDOW, TONE_HZ)
      val end = audio.amplitudeOver(plan.duration - TONE_WINDOW, TONE_WINDOW, TONE_HZ)
      withClue("the last $TONE_WINDOW of the plan carries $end at $TONE_HZ Hz against $middle in the middle") {
        end shouldBeGreaterThanOrEqual middle * TONE_KEPT
      }
    }

  @Test
  fun anOpusExportKeepsTheClickWithinOneBlockOfTheSource() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("no Opus encoder below API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      val source = probe.fixtureFile(CLICK)
      val before = decodeAudio(source)
      val plan = probe.plan(composition(source), ExportSpec(audioCodec = AudioCodec.Opus))
      val after = decodeAudio(probe.export(plan))

      val was = before.samples.indices.maxBy { abs(before.samples[it]) } * OPUS_SAMPLE_RATE.toLong() / before.sampleRate
      val now =
        after.samples.indices
          .maxBy { abs(after.samples[it]) }
          .toLong()
      val block = checkNotNull(audioBlockFrames(AudioCodec.Opus, OPUS_SAMPLE_RATE))
      withClue("the click sat at frame $was and moved to $now, one block is $block") {
        abs(now - was) shouldBeLessThanOrEqual block
      }
    }

  @Test
  fun anOpusAskBelowApi29FallsBackToAac() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("an Opus encoder exists from API 29", Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
      val verdict =
        probe.filmstrip.plan(
          composition(probe.fixtureFile(CLICK)),
          ExportSpec(audioCodec = AudioCodec.Opus),
        )

      val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
      degraded.adjustments.map { it.kind } shouldContain AdjustmentKind.CodecFallback
      degraded.plan.output.audioCodec shouldBe AudioCodec.Aac
    }

  private fun composition(file: File): Composition =
    Composition(listOf(Track(listOf(Clip(MediaSource.ofPath(file.path))))))

  private fun audioFormatOf(file: File): MediaFormat {
    val extractor = MediaExtractor()
    return try {
      extractor.setDataSource(file.path)
      (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }.first {
        it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
      }
    } finally {
      extractor.release()
    }
  }

  private companion object {
    const val CLICK = "android_click.mp4"
    const val SOURCE_RATE = 44_100
    val MIDDLE_RATES = listOf(24_000, 32_000)
    val MID_BLOCK = 650.milliseconds
    val TONE_WINDOW = 20.milliseconds
    const val TONE_HZ = 440
    const val TONE_KEPT = 0.5f
  }
}
