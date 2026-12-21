@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.test.LoopingCases
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.webcodecs.internal.BrowserPlanner
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix
import dev.jordond.filmstrip.webcodecs.internal.audio.DecodeCache
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.Float32Array
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class BrowserMixLoopMediaTest : BrowserMixCase() {
  @Test
  fun everyWholePassOfALoopingClipDecodesOnce() =
    runTest {
      val source = MediaSource.ofBytes(makeClipWithAudio(frames = CLIP_FRAMES, sampleRate = SOURCE_RATE))
      val sources = SourceCache()
      val decoded = DecodeCache()
      val run = LOOP_PASS * LOOP_PASSES + LOOP_SLACK
      val windows = mutableListOf<AudioBuffer>()
      try {
        BrowserAudioMix.mixInto(
          tracks = listOf(loopedTrackOf(source)),
          format = AudioFormat(sampleRate = OUTPUT_RATE, channelCount = 1),
          duration = run,
          sources = sources,
          window = run,
          decoded = decoded,
        ) { windows += it }
      } finally {
        sources.close()
      }

      val samples = joined(windows)
      val middle = samples.length / 2
      val size = (GAIN_BLOCK.toDouble(DurationUnit.SECONDS) * OUTPUT_RATE).roundToInt()
      withClue("the looped mix was silent, so nothing was decoded") {
        (rms(samples, middle, size) > SILENCE) shouldBe true
      }
      withClue("$LOOP_PASSES passes of one clip cost ${decoded.decodes} decodes") { decoded.decodes shouldBe 1 }
    }

  @Test
  fun aLoopingBedFollowsItsTrackFadeThroughEveryPass() =
    runTest {
      val bed = MediaSource.ofBytes(makeClipWithAudio(frames = BED_FRAMES, sampleRate = SOURCE_RATE))
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(silentPrimary(), trim = TimeRange.of(Duration.ZERO, LoopingCases.PRIMARY_RUN)))),
              Track(
                clips = listOf(Clip(bed, trim = LoopingCases.BED_TRIM)),
                content = TrackContent.Audio,
                start = LoopingCases.BED_START,
                looping = true,
                fadeIn = LoopingCases.TRACK_FADE,
              ),
            ),
          audio = AudioSpec.Keep,
        )
      val mix = mixOf(composition)

      mix.duration shouldBe LoopingCases.PRIMARY_RUN
      mix.assertLaysPasses(LoopingCases.BED_LENGTHS)
      mix.faded.length shouldBe framesOf(LoopingCases.PRIMARY_RUN)

      mix.laid.zipWithNext { earlier, later ->
        val closes = earlier.gain.gainAt(earlier.outputDuration)
        val opens = later.gain.gainAt(Duration.ZERO)
        withClue("a pass closed on $closes and the next opened on $opens, so the fade restarted") {
          (abs(opens - closes) < ResolvedGain.PRODUCT_TOLERANCE) shouldBe true
        }
      }

      val beforeTheBed = LoopingCases.BEFORE_BED
      withClue("the bed sounded at $beforeTheBed, before its track opens") {
        (rmsAt(mix.faded, beforeTheBed) <= SILENCE) shouldBe true
      }
      LoopingCases.BED_READINGS.forEach { assertLevelAt(mix, it.pass, it.into) }
    }

  @Test
  fun eachClipOfALoopingBedKeepsItsOwnLevelInEveryPass() =
    runTest {
      val bed = MediaSource.ofBytes(makeClipWithAudio(frames = BED_FRAMES, sampleRate = SOURCE_RATE))
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(silentPrimary(), trim = TimeRange.of(Duration.ZERO, LoopingCases.PRIMARY_RUN)))),
              Track(
                clips =
                  listOf(
                    Clip(bed, trim = LoopingCases.LOUD_TRIM),
                    Clip(
                      bed,
                      trim = LoopingCases.QUIET_TRIM,
                      audio = AudioLevel.Volume(LoopingCases.QUIET_VOLUME),
                    ),
                  ),
                content = TrackContent.Audio,
                start = LoopingCases.PAIR_START,
                looping = true,
              ),
            ),
          audio = AudioSpec.Keep,
        )
      val mix = mixOf(composition)

      mix.duration shouldBe LoopingCases.PRIMARY_RUN
      mix.assertLaysPasses(LoopingCases.PAIR_LENGTHS)
      mix.faded.length shouldBe framesOf(LoopingCases.PRIMARY_RUN)

      val readings = LoopingCases.PAIR_READINGS
      val loud = assertLevelAt(mix, readings.first().pass, readings.first().into)
      withClue("the bed went silent at $loud, after its first pass") {
        (rmsAt(mix.faded, loud) > SILENCE) shouldBe true
      }
      readings.drop(1).forEach { assertLevelAt(mix, it.pass, it.into) }
    }

  private class LaidMix(
    val laid: List<ResolvedClip>,
    val start: Duration,
    val duration: Duration,
    val faded: Float32Array,
    val flat: Float32Array,
  )

  private suspend fun mixOf(composition: Composition): LaidMix {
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
    val render = withClue("the looping composition lowered to no render") { lowering.graph.shouldNotBeNull() }
    val tracks = render.audioTracks
    return LaidMix(
      laid = tracks[BED_TRACK].clips,
      start = tracks[BED_TRACK].start,
      duration = render.duration,
      faded = mixed(tracks, render.duration),
      flat = mixed(tracks.atUnity(), render.duration),
    )
  }

  private fun LaidMix.assertLaysPasses(lengths: List<Duration>) {
    val expected =
      passesCovering(lengths, duration - start).map { pass ->
        Triple(pass.index, start + pass.offset, start + pass.offset + pass.length)
      }
    laid.map { Triple(it.sourceIndex, it.span.start, it.span.endExclusive) } shouldBe expected
  }

  private fun assertLevelAt(
    mix: LaidMix,
    pass: Int,
    into: Duration,
  ): Duration {
    val at = mix.laid[pass].span.start + into
    val reference = rmsAt(mix.flat, at)
    withClue("the same schedule at unity carried no tone at $at, so nothing there reads a gain") {
      (reference > SILENCE) shouldBe true
    }

    val measured = rmsAt(mix.faded, at) / reference
    val expected = mix.laid[pass].gain.gainAt(into)
    withClue("the mix read $measured at $at, and pass $pass of the plan folds to $expected $into in") {
      (abs(measured - expected) < MAX_GAIN_DRIFT) shouldBe true
    }
    return at
  }

  private suspend fun silentPrimary(): MediaSource =
    MediaSource.ofBytes(makeClip(frames = PRIMARY_FRAMES, frameRate = FrameRate.of(PRIMARY_RATE)))

  private suspend fun probed(composition: Composition): Map<MediaSource, MediaInfo> {
    val prober = BrowserProber()
    return composition.tracks
      .flatMap { it.clips }
      .map { it.source }
      .distinct()
      .associateWith { source -> prober.probe(source).shouldBeInstanceOf<ProbeResult.Success>().info }
  }

  private fun List<ResolvedTrack>.atUnity(): List<ResolvedTrack> =
    map { track ->
      ResolvedTrack(
        content = track.content,
        looping = track.looping,
        start = track.start,
        clips =
          track.clips.map { clip ->
            ResolvedClip(
              source = clip.source,
              info = clip.info,
              start = clip.start,
              end = clip.end,
              effects = clip.effects,
              gain = ResolvedGain.constant(1f, Duration.ZERO, clip.sourceDuration),
              startsAtKeyFrame = clip.startsAtKeyFrame,
              span = clip.span,
              sourceIndex = clip.sourceIndex,
              lane = clip.lane,
            )
          },
        layer = null,
      )
    }

  private suspend fun mixed(
    tracks: List<ResolvedTrack>,
    duration: Duration,
  ): Float32Array {
    val sources = SourceCache()
    try {
      val windows = mutableListOf<AudioBuffer>()
      BrowserAudioMix.mixInto(
        tracks = tracks,
        format = AudioFormat(sampleRate = OUTPUT_RATE, channelCount = 1),
        duration = duration,
        sources = sources,
        window = WINDOW,
      ) { windows += it }
      return joined(windows)
    } finally {
      sources.close()
    }
  }

  private fun loopedTrackOf(source: MediaSource): ResolvedTrack {
    var at = Duration.ZERO
    return ResolvedTrack(
      content = TrackContent.Audio,
      looping = true,
      start = Duration.ZERO,
      clips =
        List(LOOP_PASSES) {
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
                      SOURCE_RATE,
                      1,
                      null,
                      language = null,
                      isDefault = true,
                    ),
                  ),
                isExportable = true,
              ),
            start = Duration.ZERO,
            end = LOOP_PASS,
            effects = emptyList(),
            gain = ResolvedGain.constant(1f, Duration.ZERO, LOOP_PASS),
            startsAtKeyFrame = true,
            span = TimeRange.of(at, at + LOOP_PASS).also { at += LOOP_PASS },
            sourceIndex = 0,
            lane = 0,
          )
        },
      layer = null,
    )
  }

  private fun rmsAt(
    samples: Float32Array,
    at: Duration,
  ): Float {
    val size = framesOf(GAIN_BLOCK)
    return rms(samples, framesOf(at) - size / 2, size)
  }

  private companion object {
    val LOOP_PASS = 1_700.milliseconds
    const val LOOP_PASSES = 4

    const val BED_TRACK = 1

    const val BED_FRAMES = 90
    const val PRIMARY_FRAMES = 80
    const val PRIMARY_RATE = 10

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
