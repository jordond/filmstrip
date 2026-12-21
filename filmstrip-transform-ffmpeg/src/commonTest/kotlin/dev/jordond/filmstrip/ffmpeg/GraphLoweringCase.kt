package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.effect.AuxInput
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.ffmpeg.internal.lowering.DecodedFrame
import dev.jordond.filmstrip.ffmpeg.internal.lowering.GraphLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LoopedKey
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LoopedSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.loopedAsks
import dev.jordond.filmstrip.ffmpeg.internal.lowering.loopedReadOf
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassListing
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassStream
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.encode.resolveVideoBitrate
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

abstract class GraphLoweringCase {
  internal val source = MediaSource.ofPath("/clips/source.mp4")

  internal fun gridTrack(
    lengths: List<Duration>,
    start: Duration = Duration.ZERO,
  ): ResolvedTrack {
    var offset = start
    val clips =
      lengths.mapIndexed { index, length ->
        loopedClip(start = Duration.ZERO, length = length, offset = offset, sourceIndex = index).also {
          offset += length
        }
      }
    return ResolvedTrack(
      content = TrackContent.AudioAndVideo,
      looping = false,
      start = start,
      clips = clips,
      layer = null,
    )
  }

  internal fun gridInvocationFor(
    track: ResolvedTrack,
    fill: Fill = Fill.Black,
  ): Invocation {
    val negotiated = gridCompositionFor(track, fill)
    return GraphLowering(negotiated, hdrPixelFormat = null, loopedReads = loopedSourcesFor(negotiated)).build()
  }

  internal fun gridCompositionFor(
    track: ResolvedTrack,
    fill: Fill = Fill.Black,
  ): ResolvedComposition {
    val output = Size(1920, 1080)
    return ResolvedComposition(
      tracks = listOf(track),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = output,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(GRID_RATE),
          audioFormat = AudioFormat(sampleRate = 48_000, channelCount = 2),
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = output,
      fill = fill,
      duration = track.duration,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      path = ExportPath.Transcode,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      encoderName = "libx264",
    )
  }

  internal fun loopedSourcesFor(
    negotiated: ResolvedComposition,
    read: PassRead = WHOLE_PASS,
    soundRead: PassRead = read,
  ): Map<LoopedKey, LoopedSource> =
    negotiated.loopedAsks().associate { ask ->
      val laid = loopedReadOf(LOOPED_PATH, ask.laysPicture, ask.sourceLength, read)
      val sound =
        ask.sound?.let {
          loopedReadOf(LOOPED_PATH, it.readsSound, ask.sourceLength, soundRead, PassStream.Sound(it.ordinal + 1))
        }
      ask.key to LoopedSource(laid, sound)
    }

  internal fun loopingTrack(
    codec: String = "avc1",
    alpha: Boolean = false,
    content: TrackContent = TrackContent.AudioAndVideo,
  ): ResolvedTrack {
    val clips =
      passesCovering(listOf(A_LENGTH, B_LENGTH), RUN).map { pass ->
        loopedClip(
          start = if (pass.index == 0) A_START else B_START,
          length = pass.length,
          offset = pass.offset,
          sourceIndex = pass.index,
          codec = codec,
          alpha = alpha,
        )
      }
    return ResolvedTrack(
      content = content,
      looping = true,
      start = Duration.ZERO,
      clips = clips,
      layer = null,
    )
  }

  internal fun loopedClip(
    start: Duration,
    length: Duration,
    offset: Duration,
    sourceIndex: Int,
    source: MediaSource = this.source,
    codec: String = "avc1",
    alpha: Boolean = false,
    shutter: Duration? = null,
  ): ResolvedClip =
    ResolvedClip(
      source = source,
      info =
        MediaInfo(
          duration = SOURCE_LENGTH,
          video =
            VideoTrackInfo(
              codedSize = NARROW,
              displaySize = NARROW,
              rotationDegrees = 0,
              pixelAspectRatio = 1f,
              frameRate = FrameRate.of(30),
              codec = trackCodecOf(codec),
              bitDepth = 8,
              colorSpace = ColorSpace.Bt709,
              hdrTransfer = null,
              bitrate = null,
              hasAlpha = alpha,
            ),
          audioTracks =
            listOf(
              AudioTrackInfo(AudioTrackId(1), trackCodecOf("mp4a"), 48_000, 2, null, language = null, isDefault = true),
            ),
          isExportable = true,
        ),
      start = start,
      end = start + length,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, length),
      startsAtKeyFrame = false,
      span = TimeRange.of(offset, offset + length),
      sourceIndex = sourceIndex,
      lane = 0,
      placement = placementOf(NARROW, listOf(emptyList()), Size(1920, 1080)),
      shutter = shutter,
    )

  internal fun loopingInvocationFor(vararg tracks: ResolvedTrack): Invocation =
    loopingInvocationFor(tracks.toList(), WHOLE_PASS)

  internal fun loopingInvocationFor(
    tracks: List<ResolvedTrack>,
    read: PassRead,
    soundRead: PassRead = read,
  ): Invocation {
    val negotiated = loopingCompositionFor(tracks)
    val reads = loopedSourcesFor(negotiated, read, soundRead)
    return GraphLowering(negotiated, hdrPixelFormat = null, loopedReads = reads).build()
  }

  internal fun loopingCompositionFor(tracks: List<ResolvedTrack>): ResolvedComposition {
    val output = Size(1920, 1080)
    return ResolvedComposition(
      tracks = tracks,
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = output,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = resolveVideoBitrate(VideoQuality.High, VideoCodec.H264, output, FrameRate.of(30)),
          frameRate = FrameRate.of(30),
          audioFormat = AudioFormat(sampleRate = 48_000, channelCount = 2),
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = output,
      fill = Fill.Black,
      duration = tracks.maxOf { it.duration },
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      path = ExportPath.Transcode,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      encoderName = "libx264",
    )
  }

  internal fun fragmentEffect(fragment: FilterFragment): ResolvedEffect =
    ResolvedEffect(specId = EffectId("test.fragment"), effect = PlatformEffect(fragment), stage = EffectStage.Composite)

  internal fun compositionEffect(): ResolvedEffect =
    ResolvedEffect(
      specId = EffectId("test.brightness"),
      effect = PlatformEffect(FilterFragment(chain = listOf(FilterNode("eq", "brightness" to "0.1")))),
      stage = EffectStage.Color,
    )

  internal fun logoOverlay(): ResolvedEffect =
    ResolvedEffect(
      specId = EffectId("test.overlay"),
      effect =
        PlatformEffect(
          FilterFragment(
            auxInputs = listOf(AuxInput(ImageSource.ofPath("/logo.png"))),
            merge = FilterNode("overlay", "x" to "0", "y" to "0"),
          ),
        ),
      stage = EffectStage.Composite,
    )

  internal fun containedTail(
    color: String,
    output: Size = Size(1920, 1080),
  ): String {
    val rect = containedRect(output)
    return "scale=w=${rect.width}:h=${rect.height}," +
      "pad=w=${output.width}:h=${output.height}:x=${rect.left}:y=${rect.top}:color=$color"
  }

  internal fun containedRect(output: Size): PixelRect =
    placementOf(
      NARROW,
      listOf(listOf(Scale(output.height, Fit.Contain))),
      output,
    ).drawnRect.inWholePixelsOf(output)

  internal fun graphFor(
    fill: Fill,
    fit: Fit = Fit.Contain,
    output: Size = Size(1920, 1080),
    trackStart: Duration = Duration.ZERO,
    compositionEffects: List<ResolvedEffect> = emptyList(),
    hdrTransfer: HdrTransfer? = null,
    passes: Int = 1,
    sourceSize: Size = NARROW,
  ): String =
    invocationFor(
      fill,
      fit,
      output,
      trackStart,
      compositionEffects,
      hdrTransfer = hdrTransfer,
      passes = passes,
      sourceSize = sourceSize,
    ).filterGraph

  internal fun invocationFor(
    fill: Fill,
    fit: Fit = Fit.Contain,
    output: Size = Size(1920, 1080),
    trackStart: Duration = Duration.ZERO,
    compositionEffects: List<ResolvedEffect> = emptyList(),
    clipEffects: List<ResolvedEffect> = emptyList(),
    hdrTransfer: HdrTransfer? = null,
    passes: Int = 1,
    sourceSize: Size = NARROW,
    speed: Double = 1.0,
    encoderName: String? = "libx264",
    hdrPixelFormat: String? = hdrTransfer?.let { "yuv420p10le" },
    clipStart: Duration = Duration.ZERO,
    clipEnd: Duration = 2.seconds,
    sourceRate: FrameRate = FrameRate.of(30),
    sourceCodec: String = "avc1",
    sourceAlpha: Boolean = false,
    shutter: Duration? = null,
    decodes: Map<MediaSource, DecodedFrame> = emptyMap(),
    toneMaps: Boolean = false,
  ): Invocation {
    val duration = 2.seconds
    val length = outputLengthOf(duration, speed)
    val placement = placementOf(sourceSize, listOf(listOf(Scale(output.height, fit))), output)
    val info =
      MediaInfo(
        duration = duration,
        video =
          VideoTrackInfo(
            codedSize = sourceSize,
            displaySize = sourceSize,
            rotationDegrees = 0,
            pixelAspectRatio = 1f,
            frameRate = sourceRate,
            codec = trackCodecOf(sourceCodec),
            bitDepth = 8,
            colorSpace = ColorSpace.Bt709,
            hdrTransfer = if (toneMaps) HdrTransfer.Pq else null,
            bitrate = null,
            hasAlpha = sourceAlpha,
          ),
        audioTracks = emptyList(),
        isExportable = true,
      )
    val clips =
      List(passes) { pass ->
        val opens = trackStart + length * pass
        ResolvedClip(
          source = source,
          info = info,
          start = clipStart,
          end = clipEnd,
          effects = clipEffects,
          gain = ResolvedGain.constant(1f, Duration.ZERO, length),
          startsAtKeyFrame = false,
          span = TimeRange.of(opens, opens + length),
          sourceIndex = pass,
          lane = 0,
          placement = placement,
          speed = steadySpeedSteps(speed, clipEnd - clipStart),
          shutter = shutter,
        )
      }
    val track =
      ResolvedTrack(content = TrackContent.Video, looping = false, start = trackStart, clips = clips, layer = null)
    val negotiated =
      ResolvedComposition(
        tracks = listOf(track),
        compositionEffects = compositionEffects,
        output =
          OutputFormat(
            size = output,
            videoCodec = VideoCodec.H264,
            audioCodec = AudioCodec.None,
            bitrate = resolveVideoBitrate(VideoQuality.High, VideoCodec.H264, output, FrameRate.of(30)),
            frameRate = FrameRate.of(30),
            audioFormat = null,
            keyFrameSpacing = null,
            audioBitrate = null,
            container = Container.Mp4,
          ),
        layoutSize = output,
        fill = fill,
        duration = track.duration,
        hdr = if (toneMaps) ResolvedHdr.ToneMap else ResolvedHdr.Keep,
        hdrTransfer = hdrTransfer,
        path = ExportPath.Transcode,
        audio = AudioSpec.Keep,
        adjustments = emptyList(),
        encoderName = encoderName,
      )

    return GraphLowering(negotiated, hdrPixelFormat = hdrPixelFormat, decodes = decodes).build()
  }

  internal companion object {
    val SOURCE_LENGTH = 12.seconds
    internal val WHOLE_PASS: PassRead = PassListing.whole(Duration.ZERO, Duration.ZERO).read(null)
    const val LOOPED_PATH = "/clips/source.mp4"
    val TRIM_START = 4_500.milliseconds
    val TRIM_END = 7_250.milliseconds

    val A_START = 200.milliseconds
    val A_LENGTH = 1_100.milliseconds
    val B_START = 1_400.milliseconds
    val B_LENGTH = 900.milliseconds
    val RUN = 4_800.milliseconds

    const val GRID_RATE = 25
    val OFF_GRID_LENGTH = 1_010.milliseconds
    val UNDER_HALF_SLOT = 10.milliseconds
    val HALF_SLOT_START = 20.milliseconds
    val SHORT_START = 19.milliseconds

    val TOOLCHAIN =
      Toolchain(
        ffmpeg = "ffmpeg",
        ffprobe = "ffprobe",
        version = FfmpegVersion(banner = "ffmpeg version 9.0.1", major = 9, minor = 0),
        filters = emptySet(),
        encoders = setOf("libx264"),
      )

    val NARROW = Size(1440, 1080)
  }
}
