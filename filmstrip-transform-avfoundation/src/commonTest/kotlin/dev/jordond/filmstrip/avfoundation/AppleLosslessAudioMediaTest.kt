package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.writer.avEncoderCapabilities
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.CoreAudioTypes.kAudioFormatAppleLossless
import platform.CoreAudioTypes.kAudioFormatFLAC
import platform.Foundation.NSFileManager
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalForeignApi::class)
class AppleLosslessAudioMediaTest : AppleExportCase() {
  @Test
  fun `ALAC reads back sample for sample`() = lossless(AudioCodec.Alac, kAudioFormatAppleLossless)

  @Test
  fun `FLAC reads back sample for sample`() = lossless(AudioCodec.Flac, kAudioFormatFLAC)

  private fun lossless(
    codec: AudioCodec,
    formatId: UInt,
  ) = runTest(timeout = 2.minutes) {
    val noise = NoiseWav(RATE, CHANNELS, frames = RATE * 2, seed = 7)
    val composition = audioOnlyOf(noise)
    val output = TestScratch.directory + "filmstrip-apple-lossless-${codec.name}.mp4"

    filmstrip.exportOrFail(composition, ExportSpec(audioCodec = codec), output)

    audioFormatIdOf(output) shouldBe formatId
    val decoded = pcm16Of(output, RATE, CHANNELS)
    val window = RATE * CHANNELS
    val from = RATE / 2 * CHANNELS
    val expected = noise.samples.copyOfRange(from, from + window)
    val anchor = noise.samples.copyOfRange(from, from + PROBE * CHANNELS)
    val offset = offsetOf(decoded, anchor, from)
    withClue("the middle of the source is nowhere near its place in the decoded track") { (offset >= 0) shouldBe true }
    val got = decoded.copyOfRange(offset, offset + window)
    val firstDelta = expected.indices.firstOrNull { expected[it] != got[it] }
    withClue("the first sample that differs is at index $firstDelta") { firstDelta shouldBe null }
    NSFileManager.defaultManager.removeItemAtPath(output, error = null)
  }

  @Test
  fun `Auto resolves to AAC and Opus takes the nearest rate it lists`() =
    runTest(timeout = 2.minutes) {
      val composition = audioOnlyOf(NoiseWav(RATE, CHANNELS, frames = RATE, seed = 1))

      val auto = planOf(filmstrip.plan(composition, ExportSpec()))
      auto.output.audioCodec shouldBe AudioCodec.Aac

      val opus = planOf(filmstrip.plan(composition, ExportSpec(audioCodec = AudioCodec.Opus)))
      val accepted = avEncoderCapabilities().audio.first { it.codec == AudioCodec.Opus }.sampleRates
      opus.output.audioFormat
        .shouldNotBeNull()
        .sampleRate shouldBe accepted.minBy { abs(it - RATE) }
    }

  private fun planOf(verdict: Verdict): ExportPlan =
    when (verdict) {
      is Verdict.Capable -> verdict.plan
      is Verdict.Degraded -> verdict.plan
      is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
    }

  private fun offsetOf(
    decoded: ShortArray,
    anchor: ShortArray,
    expectedAt: Int,
  ): Int {
    for (shift in 0..SEARCH_FRAMES) {
      for (start in listOf(expectedAt + shift * CHANNELS, expectedAt - shift * CHANNELS)) {
        if (start < 0 || start + anchor.size > decoded.size) continue
        if (anchor.indices.all { decoded[start + it] == anchor[it] }) return start
      }
    }
    return -1
  }

  private companion object {
    const val RATE = 48_000
    const val CHANNELS = 2
    const val PROBE = 64
    const val SEARCH_FRAMES = 4_096
  }
}
