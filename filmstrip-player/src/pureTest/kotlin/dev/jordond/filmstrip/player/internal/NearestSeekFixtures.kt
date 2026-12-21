package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import kotlin.time.Duration

private val FRAME = Size(1280, 720)

internal fun nearestClip(
  start: Duration,
  end: Duration,
  spanStart: Duration,
  index: Int = 0,
  speed: SpeedSteps = steadySpeedSteps(1.0, end - start),
  source: MediaSource = MediaSource.Path("clip.mp4"),
  transitionIn: ResolvedTransition? = null,
): ResolvedClip =
  ResolvedClip(
    source = source,
    info = solidMediaInfoOf(MediaSource.Solid(ArgbColor.Black, end - start)),
    start = start,
    end = end,
    effects = emptyList(),
    gain = ResolvedGain.constant(1f, Duration.ZERO, end - start),
    startsAtKeyFrame = false,
    span = TimeRange.of(spanStart, spanStart + speed.outputLength),
    sourceIndex = index,
    lane = 0,
    speed = speed,
    transitionIn = transitionIn,
  )

internal fun nearestComposition(
  rate: FrameRate,
  clips: List<ResolvedClip>,
  duration: Duration = clips.last().span.endExclusive!!,
  looping: Boolean = false,
  layers: List<ResolvedTrack> = emptyList(),
): ResolvedComposition =
  ResolvedComposition(
    tracks = listOf(ResolvedTrack(TrackContent.Video, looping, Duration.ZERO, clips, layer = null)) + layers,
    compositionEffects = emptyList(),
    output =
      OutputFormat(
        size = FRAME,
        videoCodec = VideoCodec.H264,
        audioCodec = AudioCodec.Aac,
        bitrate = null,
        frameRate = rate,
        audioFormat = null,
        keyFrameSpacing = null,
        audioBitrate = null,
        container = Container.Mp4,
      ),
    layoutSize = FRAME,
    fill = Fill.Solid(),
    duration = duration,
    hdr = ResolvedHdr.ToneMap,
    hdrTransfer = null,
    path = ExportPath.Transcode,
    audio = AudioSpec.Keep,
    adjustments = emptyList(),
  )
