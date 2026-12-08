@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.webcodecs.internal.BrowserPlanner
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBuffer
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class BrowserCrossfadeMixMediaTest : BrowserMixCase() {
  @Test
  fun eachToneAtTheMiddleOfTheOverlapReadsItsClipsOwnGain() =
    runTest {
      val mix = mixOf(twoTones(AudioCrossfade.EqualPower), window = WHOLE)

      mix.assertAcross(listOf(HALF))
    }

  @Test
  fun eachToneKeepsItsGainAcrossAWindowEdgeInsideTheOverlap() =
    runTest {
      val mix = mixOf(twoTones(AudioCrossfade.EqualPower), window = EDGE_IN_OVERLAP)

      mix.assertAcross(listOf(QUARTER, HALF, THREE_QUARTERS))
    }

  @Test
  fun aClipAtSpeedTwoKeepsItsSourcePitchAndItsGain() =
    runTest {
      val composition = twoTones(AudioCrossfade.EqualPower, outgoingSpeed = ClipSpeed.Constant(FAST))

      mixOf(composition, window = WHOLE).assertAcross(listOf(QUARTER, HALF, THREE_QUARTERS))
      mixOf(composition, window = EDGE_IN_FAST_OVERLAP).assertAcross(listOf(QUARTER, HALF, THREE_QUARTERS))
    }

  @Test
  fun aCutHoldsTheIncomingToneSilentForAQuarterAndTheOutgoingOneForThreeQuarters() =
    runTest {
      val mix = mixOf(twoTones(AudioCrossfade.Cut), window = WHOLE)

      mix.gainOf(mix.incoming, QUARTER) shouldBe 0f
      mix.gainOf(mix.outgoing, QUARTER) shouldBe 1f
      mix.gainOf(mix.incoming, THREE_QUARTERS) shouldBe 1f
      mix.gainOf(mix.outgoing, THREE_QUARTERS) shouldBe 0f
      mix.assertAcross(listOf(QUARTER, THREE_QUARTERS))
    }

  @Test
  fun anEqualPowerFadeReadsItsGainAtAQuarterTheMiddleAndThreeQuarters() =
    runTest {
      val mix = mixOf(twoTones(AudioCrossfade.EqualPower), window = WHOLE)

      mix.assertAcross(listOf(QUARTER, HALF, THREE_QUARTERS))
    }

  @Test
  fun aLinearFadeReadsItsGainAtAQuarterTheMiddleAndThreeQuarters() =
    runTest {
      val linear = mixOf(twoTones(AudioCrossfade.Linear), window = WHOLE)
      val equalPower = mixOf(twoTones(AudioCrossfade.EqualPower), window = WHOLE)

      linear.assertAcross(listOf(QUARTER, HALF, THREE_QUARTERS))
      val apart = abs(linear.gainOf(linear.incoming, QUARTER) - equalPower.gainOf(equalPower.incoming, QUARTER))
      withClue("the two curves are $apart apart at a quarter, too close for a read to tell them apart") {
        (apart > SPLIT) shouldBe true
      }
    }

  @Test
  fun thePassesOfALoopingTrackCrossfadeAtTheWrap() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, FADE)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(silentPrimary(), trim = TimeRange.of(Duration.ZERO, LOOP_RUN)))),
              Track(
                clips =
                  listOf(
                    Clip(toneSource(TONE_OUT)).withTransitionIn(fade),
                    Clip(toneSource(TONE_IN)).withTransitionIn(fade),
                  ),
                content = TrackContent.Audio,
                looping = true,
              ),
            ),
          audio = AudioSpec.Keep,
        )

      val mix = mixOf(composition, window = WHOLE, track = 1, wrap = true)

      mix.assertAcross(listOf(QUARTER, HALF, THREE_QUARTERS))
    }

  @Test
  fun anExportOfTwoOverlappingClipsReadsEachClipsGainThroughThePlanner() =
    runTest {
      val composition = twoTones(AudioCrossfade.EqualPower)
      val engine =
        webCodecsExportEngine(
          components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
          prober = BrowserProber(),
        )
      val clips =
        engine
          .resolve(composition, autoAudioSpec())
          .shouldBeInstanceOf<ResolveResult.Resolved>()
          .composition.tracks
          .first()
          .clips
      val audio = decodeAudioSamples(outputOf(exportOf(composition, MediaSink.Uri(""), autoAudioSpec())))

      val mix = Mixed(clips, audio.samples, audio.sampleRate, TONE_OUT, TONE_IN, EXPORT_DRIFT)

      mix.assertAcross(listOf(QUARTER, HALF, THREE_QUARTERS))
    }

  private class Mixed(
    val clips: List<ResolvedClip>,
    val samples: FloatArray,
    val rate: Int,
    val outgoingHz: Int,
    val incomingHz: Int,
    val drift: Float = MAX_LEVEL_DRIFT,
  ) {
    val outgoing: ResolvedClip get() = clips[0]
    val incoming: ResolvedClip get() = clips[1]

    private val overlap: Duration get() = outgoing.endsAt - incoming.span.start

    private val ResolvedClip.endsAt: Duration get() = span.start + outputDuration

    fun at(fraction: Double): Duration = incoming.span.start + overlap * fraction

    fun gainOf(
      clip: ResolvedClip,
      fraction: Double,
    ): Float = clip.gain.gainAt(at(fraction) - clip.span.start)

    fun assertAcross(fractions: List<Double>) {
      withClue("the clips do not overlap") { (overlap > Duration.ZERO) shouldBe true }
      fractions.forEach { fraction ->
        listOf(outgoing to outgoingHz, incoming to incomingHz).forEach { (clip, hz) ->
          val expected = gainOf(clip, fraction)
          val measured = amplitude(hz, at(fraction)) / unity(clip, hz)
          withClue("the $hz Hz tone read $measured at ${at(fraction)} where its clip's gain is $expected") {
            (abs(measured - expected) <= drift) shouldBe true
          }
        }
      }
    }

    private fun unity(
      clip: ResolvedClip,
      hz: Int,
    ): Float {
      val reference = if (clip === outgoing) incoming.span.start - FLAT_AT else outgoing.endsAt + FLAT_AT
      val gain = clip.gain.gainAt(reference - clip.span.start)
      withClue("the reference point of the $hz Hz clip has gain $gain, not one") { gain shouldBe 1f }
      val level = amplitude(hz, reference)
      withClue("the $hz Hz tone read $level where its clip plays alone") { (level > SILENCE) shouldBe true }
      return level
    }

    private fun amplitude(
      hz: Int,
      at: Duration,
    ): Float {
      val length = (READ.inWholeMilliseconds * rate / 1000).toInt()
      val from = (at.inWholeMicroseconds * rate / 1_000_000).toInt() - length / 2
      return samples.toneAmplitude(hz, from, length, rate)
    }
  }

  private suspend fun twoTones(
    audio: AudioCrossfade,
    outgoingSpeed: ClipSpeed = ClipSpeed.Constant(1.0),
  ): Composition {
    val fade = Transition(TransitionKind.Dissolve, FADE, audio = audio)
    return Composition(
      tracks =
        listOf(
          Track(
            listOf(
              Clip(toneSource(TONE_OUT), speed = outgoingSpeed),
              Clip(toneSource(TONE_IN)).withTransitionIn(fade),
            ),
          ),
        ),
      audio = AudioSpec.Keep,
    )
  }

  private suspend fun mixOf(
    composition: Composition,
    window: Duration,
    track: Int = 0,
    wrap: Boolean = false,
  ): Mixed {
    val lowering =
      BrowserPlanner(listOf(BuiltInEffectResolver())).lower(
        composition = composition,
        ask =
          Ask(
            ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.Aac),
            MIX_DEVICE,
            probed(composition),
            undecodable = emptyMap(),
          ),
      )
    val render = withClue("the composition lowered to no render") { lowering.graph.shouldNotBeNull() }
    val sources = SourceCache()
    val windows = mutableListOf<AudioBuffer>()
    try {
      BrowserAudioMix.mixInto(
        tracks = render.audioTracks,
        format = AudioFormat(sampleRate = OUTPUT_RATE, channelCount = 1),
        duration = render.duration,
        sources = sources,
        window = window,
      ) { windows += it }
    } finally {
      sources.close()
    }
    val joined = joined(windows)
    val samples = FloatArray(joined.length) { joined.at(it) }
    val clips = render.audioTracks[track].clips
    return if (wrap) {
      Mixed(clips.drop(1), samples, OUTPUT_RATE, TONE_IN, TONE_OUT)
    } else {
      Mixed(clips, samples, OUTPUT_RATE, TONE_OUT, TONE_IN)
    }
  }

  private suspend fun probed(composition: Composition): Map<MediaSource, MediaInfo> {
    val prober = BrowserProber()
    return composition.tracks
      .flatMap { it.clips }
      .map { it.source }
      .distinct()
      .associateWith { source -> prober.probe(source).shouldBeInstanceOf<ProbeResult.Success>().info }
  }

  private suspend fun toneSource(hz: Int): MediaSource =
    MediaSource.ofBytes(
      makeClipWithAudio(
        frames = TONE_FRAMES,
        frameRate = FrameRate.of(TONE_RATE),
        sampleRate = OUTPUT_RATE,
        toneHzAt = { hz.toDouble() },
      ),
    )

  private suspend fun silentPrimary(): MediaSource =
    MediaSource.ofBytes(makeClip(frames = PRIMARY_FRAMES, frameRate = FrameRate.of(PRIMARY_RATE)))

  private companion object {
    const val TONE_OUT = 400
    const val TONE_IN = 700
    const val TONE_FRAMES = 120
    const val TONE_RATE = 30
    const val PRIMARY_FRAMES = 80
    const val PRIMARY_RATE = 10
    const val FAST = 2.0
    const val QUARTER = 0.25
    const val HALF = 0.5
    const val THREE_QUARTERS = 0.75
    const val MAX_LEVEL_DRIFT = 0.05f
    const val EXPORT_DRIFT = 0.1f
    const val SPLIT = 0.05f

    val FADE = 1.seconds
    val READ = 100.milliseconds
    val FLAT_AT = 500.milliseconds
    val WHOLE = 30.seconds
    val EDGE_IN_OVERLAP = 3500.milliseconds
    val EDGE_IN_FAST_OVERLAP = 1500.milliseconds
    val LOOP_RUN = 8.seconds

    val MIX_DEVICE =
      DeviceCapabilities(
        video =
          listOf(
            VideoEncoderCapability(VideoCodec.H264, null, Size(3840, 2160), Size(2, 2), null, null, false, 2),
          ),
        audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(OUTPUT_RATE), 2)),
        supportsHdrEncoding = false,
        concurrentSessionBudget = null,
      )
  }
}
