package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.audio.PlatformAudioEffect
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.ffmpeg.internal.lowering.AudioLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.AudioWindow
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FilterGraphBuilder
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSpec
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedAudioEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

abstract class AudioLoweringCase {
  internal class Lowered(
    val output: String,
    val graph: String,
    val inputs: List<InputSpec>,
  )

  internal fun lower(
    vararg tracks: ResolvedTrack,
    duration: Duration,
    channels: Int = 2,
    mixEffects: List<FilterNode> = emptyList(),
    window: AudioWindow = AudioWindow.NONE,
  ): Lowered {
    val graph = FilterGraphBuilder()
    val inputs = mutableListOf<InputSpec>()
    val format = AudioFormat(sampleRate = 48_000, channelCount = channels)
    val output =
      AudioLowering(composition(tracks.toList(), duration, format, mixEffects), graph, inputs, window) {
        track,
        clip,
        ->
        "t${track}c$clip"
      }.build()
    return Lowered(output, graph.build(output), inputs)
  }

  internal fun lower(
    track: ResolvedTrack,
    duration: Duration,
    channels: Int = 2,
  ): Lowered = lower(*arrayOf(track), duration = duration, channels = channels)

  internal fun track(
    content: TrackContent,
    vararg clips: ResolvedClip,
    start: Duration = Duration.ZERO,
    overlap: Duration = Duration.ZERO,
  ): ResolvedTrack {
    var at = start
    val laid =
      clips.mapIndexed { index, clip ->
        val placed = clip.laidAt(if (index == 0) at else at - overlap)
        placed.also { at = it.span.endExclusive!! }
      }
    return ResolvedTrack(content = content, looping = false, start = start, clips = laid, layer = null)
  }

  internal fun clip(
    length: Duration,
    from: Duration = Duration.ZERO,
    hasAudio: Boolean = true,
    gain: Float = 1f,
    curve: ResolvedGain = ResolvedGain.constant(gain, Duration.ZERO, length),
    speed: Double = 1.0,
    effects: List<FilterNode> = emptyList(),
    steps: SpeedSteps = steadySpeedSteps(speed, length),
  ): ResolvedClip =
    ResolvedClip(
      audioEffects = effects.asAudioEffects(),
      source = MediaSource.ofPath("/clips/sound.m4a"),
      info =
        MediaInfo(
          duration = 10.seconds,
          video = null,
          audioTracks =
            listOfNotNull(
              if (hasAudio) {
                AudioTrackInfo(
                  AudioTrackId(1),
                  trackCodecOf("mp4a"),
                  48_000,
                  2,
                  null,
                  language = null,
                  isDefault = true,
                )
              } else {
                null
              },
            ),
          isExportable = true,
        ),
      start = from,
      end = from + length,
      effects = emptyList(),
      gain = curve,
      startsAtKeyFrame = false,
      span = TimeRange.of(Duration.ZERO, steps.outputLength),
      sourceIndex = 0,
      lane = 0,
      speed = steps,
    )

  internal fun ResolvedClip.laidAt(at: Duration): ResolvedClip =
    ResolvedClip(
      source = source,
      info = info,
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = TimeRange.of(at, at + outputDuration),
      sourceIndex = sourceIndex,
      lane = 0,
      speed = speed,
      audioEffects = audioEffects,
    )

  internal fun List<FilterNode>.asAudioEffects(): List<ResolvedAudioEffect> =
    if (isEmpty()) emptyList() else listOf(ResolvedAudioEffect(EffectId("test.filters"), PlatformAudioEffect(this)))

  internal fun composition(
    tracks: List<ResolvedTrack>,
    duration: Duration,
    format: AudioFormat?,
    mixEffects: List<FilterNode> = emptyList(),
  ): ResolvedComposition =
    ResolvedComposition(
      mixAudioEffects = mixEffects.asAudioEffects(),
      tracks = tracks,
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = OUTPUT,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = format,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = OUTPUT,
      fill = Fill.Black,
      duration = duration,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      path = ExportPath.Transcode,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
    )

  internal companion object {
    val OUTPUT = Size(1280, 720)
    val ECHO = FilterNode("aecho", "in_gain" to "0.8")
    const val STEREO_FORMAT = "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo"
  }
}
