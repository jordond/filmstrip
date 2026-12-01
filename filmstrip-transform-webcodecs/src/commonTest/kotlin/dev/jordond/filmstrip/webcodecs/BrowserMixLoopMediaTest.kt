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

/**
 * A looping clip through the windowed mix: each whole pass decodes once, and a bed keeps its fade and each
 * clip's level in every pass.
 */
class BrowserMixLoopMediaTest : BrowserMixCase() {
  // A looping track lays the same clip down over and over, and every pass a window holds whole asks
  // the source for the same stretch, so the run of them is one decode. A key measured from each
  // pass's own offset drifts by an ulp between passes and decodes every one of them, which nothing
  // in the rendered output would show.
  @Test
  fun everyWholePassOfALoopingClipDecodesOnce() =
    runTest {
      val source = MediaSource.Bytes(makeClipWithAudio(frames = CLIP_FRAMES, sampleRate = SOURCE_RATE))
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

      // Without a tone in the output the decode could have come back empty and been cached as
      // nothing, which would count one decode and prove nothing.
      val samples = joined(windows)
      val middle = samples.length / 2
      val size = (GAIN_BLOCK.toDouble(DurationUnit.SECONDS) * OUTPUT_RATE).roundToInt()
      withClue("the looped mix was silent, so nothing was decoded") {
        (rms(samples, middle, size) > SILENCE) shouldBe true
      }
      withClue("$LOOP_PASSES passes of one clip cost ${decoded.decodes} decodes") { decoded.decodes shouldBe 1 }
    }

  /**
   * One trimmed clip on a looping track that opens late, under a track fade written over the whole
   * run. Every pass has to sound at the level the plan folded for where that pass falls in the
   * fade, and the run has to stop where the composition does rather than at the end of a pass.
   *
   * The two readings inside the ramp sit a quarter and three quarters along it, since a reading at
   * its midpoint agrees with a curve that is off by a factor as well as with the right one.
   */
  @Test
  fun aLoopingBedFollowsItsTrackFadeThroughEveryPass() =
    runTest {
      val bed = MediaSource.Bytes(makeClipWithAudio(frames = BED_FRAMES, sampleRate = SOURCE_RATE))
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

      // A planner that restarted the ramp in every pass would fold each of them the same way and
      // the mix would agree with it, so what says the fade is one ramp over the whole run is that
      // each pass opens on the gain the pass before it closed on.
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

  /**
   * Two clips on one looping track, told apart by the level the plan folded for each of them. Every
   * pass lays the loud clip then the quiet one, and the run cuts the loud one short in the last
   * pass.
   *
   * The quiet clip is read in two different passes, which is what separates a track laid pass by
   * pass from one that played its first pass and stopped.
   */
  @Test
  fun eachClipOfALoopingBedKeepsItsOwnLevelInEveryPass() =
    runTest {
      val bed = MediaSource.Bytes(makeClipWithAudio(frames = BED_FRAMES, sampleRate = SOURCE_RATE))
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

      // Two ways this fails: the bed going silent after its first pass, which the tone reading
      // catches, and the quiet clip playing over the loud one rather than after it, which reads as
      // the two summed rather than as the quieter alone and so misses the level the plan folded.
      val readings = LoopingCases.PAIR_READINGS
      val loud = assertLevelAt(mix, readings.first().pass, readings.first().into)
      withClue("the bed went silent at $loud, after its first pass") {
        (rmsAt(mix.faded, loud) > SILENCE) shouldBe true
      }
      readings.drop(1).forEach { assertLevelAt(mix, it.pass, it.into) }
    }

  /**
   * The bed track as the planner laid it, and that plan mixed twice: once at the gains it folded,
   * and once with every one of them at unity.
   */
  private class LaidMix(
    val laid: List<ResolvedClip>,
    val start: Duration,
    val duration: Duration,
    val faded: Float32Array,
    val flat: Float32Array,
  )

  /**
   * Plans [composition] the way an export does and mixes what it laid, so every expectation below
   * is the planner's own rather than a number written out again here.
   */
  private suspend fun mixOf(composition: Composition): LaidMix {
    val lowering =
      BrowserPlanner(listOf(BuiltInEffectResolver())).lower(
        composition = composition,
        ask =
          Ask(
            ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.Aac),
            MIX_DEVICE,
            probed(composition),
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

  /**
   * Pins every laid pass of the bed track by which clip of the track it plays and by the span it
   * holds, against the run [passesCovering] derives for [lengths] over this mix.
   */
  private fun LaidMix.assertLaysPasses(lengths: List<Duration>) {
    val expected =
      passesCovering(lengths, duration - start).map { pass ->
        Triple(pass.index, start + pass.offset, start + pass.offset + pass.length)
      }
    laid.map { Triple(it.sourceIndex, it.span.start, it.span.endExclusive) } shouldBe expected
  }

  /**
   * Asserts the gain the mix applied [into] pass [pass] is the one the plan folded there, and hands
   * back the instant it read so a caller measuring the same place again spells the pass once.
   *
   * The instant comes off the slot the planner laid rather than being worked out here. The reading
   * is the ratio of this mix's block energy to the same block of the same schedule at unity, which
   * divides the tone, the codec and the resampler back out and leaves the gain. The fixtures carry
   * one tone between them, so a level is what tells two clips apart here rather than a frequency.
   */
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

  /**
   * A clip long enough to hold the composition open for the whole run, carrying no audio track of
   * its own. The fixtures here have one tone between them, so a primary that sounded would be
   * measured along with the bed rather than under it.
   */
  private suspend fun silentPrimary(): MediaSource =
    MediaSource.Bytes(makeClip(frames = PRIMARY_FRAMES, frameRate = FrameRate.of(PRIMARY_RATE)))

  private suspend fun probed(composition: Composition): Map<MediaSource, MediaInfo> {
    val prober = BrowserProber()
    return composition.tracks
      .flatMap { it.clips }
      .map { it.source }
      .distinct()
      .associateWith { source -> prober.probe(source).shouldBeInstanceOf<ProbeResult.Success>().info }
  }

  /**
   * The same schedule with every laid gain at unity, which is what a reading is divided by.
   */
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
            )
          },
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

  /**
   * One short window of [source] laid down [LOOP_PASSES] times, the way the planner lays a looping
   * track, with each pass carrying the slot it was laid at.
   */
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
          )
        },
    )
  }

  /**
   * The energy of one block centred on [at], which is what a reading at an instant measures.
   */
  private fun rmsAt(
    samples: Float32Array,
    at: Duration,
  ): Float {
    val size = framesOf(GAIN_BLOCK)
    return rms(samples, framesOf(at) - size / 2, size)
  }

  private companion object {
    // Short enough that several passes of it fit inside one window whole, which is where a repeated
    // pass is meant to cost nothing, and not a round binary fraction: a key measured from each
    // pass's own offset lands on the same double for a half second whatever the offset, so a half
    // second would collapse to one slice however the key was built.
    val LOOP_PASS = 1_700.milliseconds
    const val LOOP_PASSES = 4

    // Which track of the looping cases the bed is, once the planner has laid them.
    const val BED_TRACK = 1

    // Three seconds of bed at thirty frames a second, and a primary long enough to hold the
    // composition open for the whole run.
    const val BED_FRAMES = 90
    const val PRIMARY_FRAMES = 80
    const val PRIMARY_RATE = 10

    // Enough for the planner to settle on a transcode with a mix, which is the path an export
    // carrying a bed takes. Nothing here is measured, so the ladder's own picks never show.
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
