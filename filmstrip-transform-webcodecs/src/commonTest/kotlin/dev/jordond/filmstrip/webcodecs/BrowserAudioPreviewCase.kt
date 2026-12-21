@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.audio.StretchedAudio
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserAudioPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import io.kotest.matchers.floats.plusOrMinus as floatPlusOrMinus

@OptIn(ExperimentalFilmstripApi::class)
abstract class BrowserAudioPreviewCase {
  internal class Given(
    val clip: ResolvedClip,
    val opensAt: Duration,
    val curve: ResolvedGain,
  ) {
    fun assertFollows(length: Duration = SLICE) {
      val from = opensAt - clip.span.start
      listOf(Duration.ZERO, length / 2, length).forEach { at ->
        withClue("slice at $opensAt, $at in") {
          curve.gainAt(at) shouldBe (clip.gain.gainAt(from + at) floatPlusOrMinus GAIN_DRIFT)
        }
      }
    }
  }

  internal suspend fun gainsGiven(
    clips: List<ResolvedClip>,
    pumps: Int,
  ): List<Given> {
    val sources = SourceCache()
    val given = mutableListOf<Given>()
    val track =
      ResolvedTrack(TrackContent.AudioAndVideo, looping = false, start = Duration.ZERO, clips = clips, layer = null)
    val preview =
      BrowserAudioPreview({ listOf(track) }, sources, onGain = { clip, at, curve ->
        given +=
          Given(clip, at, curve)
      })
    try {
      preview.start(Duration.ZERO)
      repeat(pumps) { preview.pump(PUMP_STEP * (it + 1)) }
    } finally {
      preview.release()
      sources.close()
    }
    return given
  }

  internal suspend fun scheduledFrom(
    clip: ResolvedClip,
    from: Duration,
    pumps: Int = 0,
  ): List<StretchedAudio> {
    val sources = SourceCache()
    val slices = mutableListOf<StretchedAudio>()
    val track =
      ResolvedTrack(
        TrackContent.AudioAndVideo,
        looping = false,
        start = Duration.ZERO,
        clips = listOf(clip),
        layer = null,
      )
    val preview = BrowserAudioPreview({ listOf(track) }, sources) { slices += it }
    try {
      preview.start(from)
      repeat(pumps) { preview.pump(from + PUMP_STEP * (it + 1)) }
    } finally {
      preview.release()
      sources.close()
    }
    return slices
  }

  internal suspend fun plannedSource(): MediaSource =
    MediaSource.ofBytes(makeClipWithAudio(frames = PLANNED_FRAMES, frameRate = FrameRate.of(PLANNED_RATE)))

  internal suspend fun steppedSource(): MediaSource =
    MediaSource.ofBytes(
      makeClipWithAudio(frames = (STEPPED_LENGTH.toDouble(DurationUnit.SECONDS) * 30).roundToInt()) { seconds ->
        if (seconds.seconds < TONE_STEP) LOW_HZ else HIGH_HZ
      },
    )

  internal fun spedClip(
    source: MediaSource,
    speed: Double,
    end: Duration = STEPPED_LENGTH,
    gain: ResolvedGain? = null,
    opensAt: Duration = Duration.ZERO,
  ): ResolvedClip {
    val length = outputLengthOf(end, speed)
    return ResolvedClip(
      source = source,
      info =
        MediaInfo(
          duration = end,
          video = null,
          audioTracks =
            listOf(
              AudioTrackInfo(CLIP_AUDIO_TRACK, trackCodecOf("opus"), RATE, 1, null, language = null, isDefault = true),
            ),
          isExportable = true,
        ),
      start = Duration.ZERO,
      end = end,
      effects = emptyList(),
      gain = gain ?: ResolvedGain.constant(1f, Duration.ZERO, length),
      startsAtKeyFrame = true,
      span = TimeRange.of(opensAt, opensAt + length),
      sourceIndex = 0,
      lane = 0,
      speed = steadySpeedSteps(speed, end),
    )
  }

  internal fun List<StretchedAudio>.joined(): FloatArray {
    val joined = FloatArray(sumOf { it.frames })
    var at = 0
    forEach { slice ->
      slice.channels[0].copyInto(joined, at)
      at += slice.frames
    }
    return joined
  }

  internal class TrackReads(
    private val onRead: () -> Unit = {},
  ) {
    var count: Int = 0
      private set

    fun tracks(): List<ResolvedTrack> {
      count++
      onRead()
      return emptyList()
    }
  }

  internal companion object {
    val FROM = 5.seconds
    val LATER = 8.seconds
    const val RATE = 48_000
    const val LOW_HZ = 440.0
    const val HIGH_HZ = 880.0
    const val FRAME_SECONDS = 1.0 / RATE
    const val JOIN_TOLERANCE_SECONDS = 1e-9
    const val MAX_STEP = 0.05f
    val STEPPED_LENGTH = 2.seconds
    val PLANNED_FADE = 1.seconds
    const val PLANNED_FRAMES = 60
    const val PLANNED_RATE = 30
    const val PLANNED_PUMPS = 10
    val TONE_STEP = 1.seconds
    val PUMP_STEP = 250.milliseconds
    val SLICE = 250.milliseconds
    val FADE = 750.milliseconds
    val DIP_DOWN = 400.milliseconds
    val DIP_UP = 800.milliseconds
    val CUT_AT = 600.milliseconds
    val OVERLAP_AT = 500.milliseconds
    const val LOW_GAIN = 0.2f
    const val GAIN_DRIFT = 1e-4f
  }
}
