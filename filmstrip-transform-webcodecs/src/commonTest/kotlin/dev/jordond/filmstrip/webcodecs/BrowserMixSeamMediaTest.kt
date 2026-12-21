@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.Float32Array
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.toDuration

class BrowserMixSeamMediaTest : BrowserMixCase() {
  @Test
  fun aMixedToneRunsUnbroken() =
    runTest {
      val samples = mixToneOf(sampleRate = OUTPUT_RATE)

      samples.length shouldBe expectedFrames()
      assertUnbroken(samples)
    }

  @Test
  fun aMixedToneResampledFromAnotherRateRunsUnbroken() =
    runTest {
      val samples = mixToneOf(sampleRate = 44_100)

      samples.length shouldBe expectedFrames()
      assertUnbroken(samples)
    }

  @Test
  fun windowedAndOneShotAgree() =
    runTest {
      val windowed = mixToneOf(sampleRate = 44_100)
      val oneShot = mixToneOf(sampleRate = 44_100, window = MIX_DURATION)

      windowed.length shouldBe oneShot.length
      var worst = 0f
      for (index in 0 until oneShot.length) {
        worst = maxOf(worst, abs(oneShot.at(index) - windowed.at(index)))
      }
      withClue("windowed and one-shot mixes diverged by $worst") { (worst < MAX_DIVERGENCE) shouldBe true }
    }

  @Test
  fun aFadeCrossingWindowBoundariesFollowsItsCurve() =
    runTest {
      val bytes = makeClipWithAudio(frames = CLIP_FRAMES, sampleRate = SOURCE_RATE)
      val fade = ResolvedGain(listOf(GainSegment(Duration.ZERO, CLIP_DURATION, FADE_FROM, FADE_TO)))
      val flat = mixToneOf(sampleRate = SOURCE_RATE, bytes = bytes)
      val faded = mixToneOf(sampleRate = SOURCE_RATE, bytes = bytes, gain = fade)

      faded.length shouldBe flat.length
      assertFollows(faded, flat, fade)
    }

  private suspend fun mixToneOf(
    sampleRate: Int,
    window: Duration = WINDOW,
    gain: ResolvedGain = FLAT,
    bytes: ByteArray? = null,
  ): Float32Array {
    val source = MediaSource.ofBytes(bytes ?: makeClipWithAudio(frames = CLIP_FRAMES, sampleRate = sampleRate))
    val sources = SourceCache()
    try {
      val windows = mutableListOf<AudioBuffer>()
      BrowserAudioMix.mixInto(
        tracks = listOf(trackOf(source, sampleRate, gain)),
        format = AudioFormat(sampleRate = OUTPUT_RATE, channelCount = 1),
        duration = MIX_DURATION,
        sources = sources,
        window = window,
      ) { windows += it }
      return joined(windows)
    } finally {
      sources.close()
    }
  }

  private fun trackOf(
    source: MediaSource,
    sampleRate: Int,
    gain: ResolvedGain,
  ): ResolvedTrack =
    ResolvedTrack(
      content = TrackContent.AudioAndVideo,
      looping = false,
      start = Duration.ZERO,
      clips =
        listOf(
          ResolvedClip(
            source = source,
            info =
              MediaInfo(
                duration = CLIP_DURATION,
                video = null,
                audioTracks =
                  listOf(
                    AudioTrackInfo(
                      CLIP_AUDIO_TRACK,
                      trackCodecOf("opus"),
                      sampleRate,
                      1,
                      null,
                      language = null,
                      isDefault = true,
                    ),
                  ),
                isExportable = true,
              ),
            start = Duration.ZERO,
            end = CLIP_DURATION,
            effects = emptyList(),
            gain = gain,
            startsAtKeyFrame = true,
            span = TimeRange.of(Duration.ZERO, CLIP_DURATION),
            sourceIndex = 0,
            lane = 0,
          ),
        ),
      layer = null,
    )

  private fun assertUnbroken(samples: Float32Array) {
    val from = (ANALYSIS_MARGIN.toDouble(DurationUnit.SECONDS) * OUTPUT_RATE).roundToInt()
    val to = samples.length - from

    var maxStep = 0f
    for (index in from + 1 until to) {
      maxStep = maxOf(maxStep, abs(samples.at(index) - samples.at(index - 1)))
    }
    withClue("the mix stepped by $maxStep between two frames, expected a continuous tone") {
      (maxStep < MAX_STEP) shouldBe true
    }

    val blocks = blockEnergy(samples, from, to)
    val median = blocks.sorted()[blocks.size / 2]
    val quietest = blocks.min()
    withClue("the analysed span was silent, median block energy was $median") { (median > SILENCE) shouldBe true }
    withClue("one block of the mix fell to $quietest against a median of $median, expected an unbroken tone") {
      (quietest > median * MIN_BLOCK_RATIO) shouldBe true
    }
  }

  private fun assertFollows(
    faded: Float32Array,
    flat: Float32Array,
    fade: ResolvedGain,
  ) {
    val from = (ANALYSIS_MARGIN.toDouble(DurationUnit.SECONDS) * OUTPUT_RATE).roundToInt()
    val to = faded.length - from
    val size = (GAIN_BLOCK.toDouble(DurationUnit.SECONDS) * OUTPUT_RATE).roundToInt()

    var measured = 0
    var worst = 0f
    var worstAt = Duration.ZERO
    for (start in from until to - size step size) {
      val reference = rms(flat, start, size)
      if (reference <= SILENCE) continue
      val at = ((start + size / 2).toDouble() / OUTPUT_RATE).toDuration(DurationUnit.SECONDS)
      val drift = abs(rms(faded, start, size) / reference - fade.gainAt(at))
      measured++
      if (drift > worst) {
        worst = drift
        worstAt = at
      }
    }

    withClue("only $measured blocks carried enough tone to measure the fade") {
      (measured > MIN_MEASURED_BLOCKS) shouldBe true
    }
    withClue("the mix was off its fade by $worst at $worstAt") { (worst < MAX_GAIN_DRIFT) shouldBe true }
  }

  private fun blockEnergy(
    samples: Float32Array,
    from: Int,
    to: Int,
  ): List<Float> {
    val size = (BLOCK.toDouble(DurationUnit.SECONDS) * OUTPUT_RATE).roundToInt()
    return (from until to - size step size).map { start -> rms(samples, start, size) }
  }

  private fun expectedFrames(): Int = framesOf(MIX_DURATION)

  private companion object {
    const val MAX_DIVERGENCE = 0.02f

    const val FADE_FROM = 1f
    const val FADE_TO = 0.25f

    const val MIN_MEASURED_BLOCKS = 100
  }
}
