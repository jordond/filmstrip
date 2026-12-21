package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.encode.resolveAudioBitrate
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.duration
import platform.AVFoundation.estimatedDataRate
import platform.CoreAudioTypes.kAudioFormatOpus
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit

@OptIn(ExperimentalForeignApi::class)
class AppleOpusBitrateHardwareTest : AppleExportCase() {
  @Test
  fun `an Opus export lands near the bitrate the plan settled on`() =
    runTest(timeout = 3.minutes) {
      for (asked in listOf(Bitrate.kbps(24), Bitrate.kbps(192))) {
        val composition = audioOnlyOf(NoiseWav(48_000, 2, 48_000 * 6, seed = 3))
        val spec = ExportSpec(audioCodec = AudioCodec.Opus, audioBitrate = asked)
        val output = TestScratch.directory + "filmstrip-apple-opus-bitrate.mp4"

        val plan = planOf(composition, spec)
        val format = plan.output.audioFormat.shouldNotBeNull()
        val planned = plan.output.audioBitrate.shouldNotBeNull()
        planned shouldBe resolveAudioBitrate(spec, AudioCodec.Opus, format, null)

        val finished = filmstrip.export(plan, MediaSink.ofPath(output)).toList().last()
        if (finished is ExportStatus.Failure) error(finished.error.message)
        finished.shouldBeInstanceOf<ExportStatus.Success>()

        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(output), options = null)
        val written = audioTrackOf(output).estimatedDataRate.toDouble()
        withClue("measured $written bps against a planned $planned") {
          written shouldBe (planned.bitsPerSecond.toDouble() plusOrMinus planned.bitsPerSecond * TOLERANCE)
        }
        val decoded = CMTimeGetSeconds(asset.duration)
        val expected = plan.duration.toDouble(DurationUnit.SECONDS)
        withClue("decoded $decoded s against $expected s") { (abs(decoded - expected) <= FRAME_SECONDS) shouldBe true }
        NSFileManager.defaultManager.removeItemAtPath(output, error = null)
      }
    }

  private suspend fun planOf(
    composition: Composition,
    spec: ExportSpec,
  ): ExportPlan =
    when (val verdict = filmstrip.plan(composition, spec)) {
      is Verdict.Capable -> verdict.plan
      is Verdict.Degraded -> verdict.plan
      is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
    }

  private companion object {
    const val TOLERANCE = 0.15
    const val FRAME_SECONDS = 0.02
  }
}
