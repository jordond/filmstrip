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
import dev.jordond.filmstrip.ffmpeg.internal.lowering.GraphLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the graph lowering suites share: the compositions they lower and the readings taken off the graph
 * that comes back.
 */
abstract class GraphLoweringCase {
  internal val source = MediaSource.of("/clips/source.mp4")

  /**
   * One clip per length, laid end to end from [start] the way the planner lays a track, each reading
   * the head of a source of its own.
   */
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
    return ResolvedTrack(content = TrackContent.AudioAndVideo, looping = false, start = start, clips = clips)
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

  /**
   * The read every looping clip of [negotiated] lowers with: [read] laid once a pass for its picture and [soundRead]
   * for its sound, the way the engine lays what it proved.
   */
  internal fun loopedSourcesFor(
    negotiated: ResolvedComposition,
    read: PassRead = WHOLE_PASS,
    soundRead: PassRead = read,
  ): Map<Int, LoopedSource> =
    negotiated.loopedAsks().associate { ask ->
      val laid = loopedReadOf(LOOPED_PATH, ask.laysPicture, ask.sourceLength, read)
      val sound =
        ask.sound?.let {
          loopedReadOf(LOOPED_PATH, it.readsSound, ask.sourceLength, soundRead, PassStream.Sound(it.ordinal + 1))
        }
      ask.sourceIndex to LoopedSource(laid, sound)
    }

  /**
   * Two clips laid down two and a half times over, scheduled by the shared [passesCovering] rather
   * than written out here, so a change to how a run is laid reaches this backend's test too.
   */
  internal fun loopingTrack(): ResolvedTrack {
    val clips =
      passesCovering(listOf(A_LENGTH, B_LENGTH), RUN).map { pass ->
        loopedClip(
          start = if (pass.index == 0) A_START else B_START,
          length = pass.length,
          offset = pass.offset,
          sourceIndex = pass.index,
        )
      }
    return ResolvedTrack(content = TrackContent.AudioAndVideo, looping = true, start = Duration.ZERO, clips = clips)
  }

  internal fun loopedClip(
    start: Duration,
    length: Duration,
    offset: Duration,
    sourceIndex: Int,
    source: MediaSource = this.source,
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
              codec = trackCodecOf("avc1"),
              bitDepth = 8,
              colorSpace = ColorSpace.Bt709,
              hdrTransfer = null,
              bitrate = null,
              hasAlpha = false,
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
      placement = placementOf(NARROW, listOf(emptyList()), Size(1920, 1080)),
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
            auxInputs = listOf(AuxInput(ImageSource.of("/logo.png"))),
            merge = FilterNode("overlay", "x" to "0", "y" to "0"),
          ),
        ),
      stage = EffectStage.Composite,
    )

  // The plain tail a NARROW clip contained in [output] ends on, read off the shared placement.
  internal fun containedTail(
    color: String,
    output: Size = Size(1920, 1080),
  ): String {
    val rect = containedRect(output)
    return "scale=w=${rect.width}:h=${rect.height}," +
      "pad=w=${output.width}:h=${output.height}:x=${rect.left}:y=${rect.top}:color=$color"
  }

  // Where a NARROW clip the helpers below lay is drawn in [output], in ffmpeg's whole pixels.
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
            codec = trackCodecOf("avc1"),
            bitDepth = 8,
            colorSpace = ColorSpace.Bt709,
            hdrTransfer = null,
            bitrate = null,
            hasAlpha = false,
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
          placement = placement,
          speed = speed,
        )
      }
    val track = ResolvedTrack(content = TrackContent.Video, looping = false, start = trackStart, clips = clips)
    val negotiated =
      ResolvedComposition(
        tracks = listOf(track),
        compositionEffects = compositionEffects,
        output =
          OutputFormat(
            size = output,
            videoCodec = VideoCodec.H264,
            audioCodec = AudioCodec.None,
            bitrate = null,
            frameRate = FrameRate.of(30),
            audioFormat = null,
            keyFrameSpacing = null,
            audioBitrate = null,
            container = Container.Mp4,
          ),
        layoutSize = output,
        fill = fill,
        duration = track.duration,
        hdr = ResolvedHdr.Keep,
        hdrTransfer = hdrTransfer,
        path = ExportPath.Transcode,
        audio = AudioSpec.Keep,
        adjustments = emptyList(),
        encoderName = encoderName,
      )

    return GraphLowering(negotiated, hdrPixelFormat = hdrPixelFormat).build()
  }

  internal companion object {
    // A source long enough to hold a window clear of both its ends, and a window that sits there.
    val SOURCE_LENGTH = 12.seconds
    internal val WHOLE_PASS: PassRead = PassListing.whole(Duration.ZERO, Duration.ZERO).read(null)
    const val LOOPED_PATH = "/clips/source.mp4"
    val TRIM_START = 4_500.milliseconds
    val TRIM_END = 7_250.milliseconds

    // Two windows of a looping run and the run they cover. No two of them divide evenly, so the run
    // lays A B A B and then cuts a fifth pass short, and a pass counted the wrong way round lands
    // somewhere the assertions can see.
    val A_START = 200.milliseconds
    val A_LENGTH = 1_100.milliseconds
    val B_START = 1_400.milliseconds
    val B_LENGTH = 900.milliseconds
    val RUN = 4_800.milliseconds

    // The output rate the grid tests lay clips on, and lengths and starts placed against its 40 ms slot:
    // 1.010 s is a quarter of a slot past a whole number of them, 10 ms covers no half way point, 20 ms
    // is exactly half a slot and 19 ms is just short of it.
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

    // A four by three source, which leaves bars in the sixteen by nine frame most of these graphs write.
    val NARROW = Size(1440, 1080)
  }
}
