package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.geometry.ClipPlacement
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.cinterop.value
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetTrackSegment
import platform.AVFoundation.AVAudioMixInputParameters
import platform.AVFoundation.segments
import platform.AVFoundation.timeRange
import platform.AVFoundation.tracksWithMediaType
import platform.CoreMedia.CMTimeRange
import platform.CoreMedia.CMTimeRangeGetEnd
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the AVFoundation composition suites share: the resolved compositions they lower, and the readers that
 * turn a lowered track into segments and volume ramps.
 */
@OptIn(ExperimentalForeignApi::class)
abstract class AvCompositionCase {
  internal fun imageClip(duration: Duration): ResolvedClip =
    ResolvedClip(
      source = MediaSource.Image(PHOTO_IMAGE, duration),
      info = imageMediaInfoOf(Size(640, 360), EXIF_ORIENTATION_NORMAL, "png", duration),
      start = Duration.ZERO,
      end = duration,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, duration),
      startsAtKeyFrame = false,
      span = TimeRange.of(Duration.ZERO, duration),
      sourceIndex = 0,
    )

  internal suspend fun resolved(
    clips: List<ResolvedClip>,
    duration: Duration,
  ): AvComposition = resolvedComposition(clips, duration).toAvComposition()

  /**
   * Two one second clips with a 10 ms one between them, at [GRID_RATE], so the middle one covers no slot. It reads its
   * own size, so a span built from it is told apart from one built from either neighbour.
   */
  internal fun sliverBetweenTwoClips(): ResolvedComposition {
    val first = fixture("apple_export_a.mp4")
    val second = fixture("apple_export_b.mp4")
    val third = fixture("apple_export_portrait.mp4")

    return resolvedComposition(
      clips =
        listOf(
          clip(first, Size(640, 360), Duration.ZERO, 1.seconds),
          clip(second, Size(480, 270), Duration.ZERO, SLIVER),
          clip(third, Size(360, 640), Duration.ZERO, 1.seconds),
        ),
      duration = 2.seconds + SLIVER,
      frameRate = FrameRate.of(GRID_RATE),
    )
  }

  /**
   * These clips carrying the spans a planner would have derived for them, laid end to end from
   * [from]. The lowering reads the span rather than working an offset out again, so a fixture has
   * to hold the same slots a plan would.
   */
  internal fun laidFrom(
    from: Duration,
    clips: List<ResolvedClip>,
  ): List<ResolvedClip> {
    var at = from
    return clips.map { clip -> clip.laidAt(at).also { at += clip.sourceDuration } }
  }

  internal fun ResolvedClip.laidAt(at: Duration): ResolvedClip =
    ResolvedClip(
      source = source,
      info = info,
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = TimeRange.of(at, at + sourceDuration),
      sourceIndex = sourceIndex,
      placement = placement,
      canvasEffectIndices = canvasEffectIndices,
      speed = speed,
      audioTrack = audioTrack,
    )

  internal fun loopingResolved(
    clips: List<ResolvedClip>,
    start: Duration,
    duration: Duration,
    frameRate: FrameRate = FrameRate.of(FRAME_RATE),
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = TrackContent.AudioAndVideo,
            looping = true,
            start = start,
            clips = clips,
          ),
        ),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = OUTPUT,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = frameRate,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = OUTPUT,
      fill = Fill.Black,
      duration = duration,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )

  internal fun resolvedComposition(
    clips: List<ResolvedClip>,
    duration: Duration,
    frameRate: FrameRate = FrameRate.of(FRAME_RATE),
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = TrackContent.AudioAndVideo,
            looping = false,
            start = Duration.ZERO,
            clips = laidFrom(Duration.ZERO, clips),
          ),
        ),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = OUTPUT,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = frameRate,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = OUTPUT,
      fill = Fill.Black,
      duration = duration,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )

  internal suspend fun threeClips(): AvComposition = threeClipsResolved().toAvComposition()

  /**
   * Three clips laid end to end at [FRAME_RATE], the last one held at [trailingGain].
   */
  internal fun threeClipsResolved(trailingGain: Float = 1f): ResolvedComposition {
    val first = fixture("apple_export_a.mp4")
    val second = fixture("apple_export_b.mp4")
    val trailing = 1_033.milliseconds

    return ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = TrackContent.AudioAndVideo,
            looping = false,
            start = Duration.ZERO,
            clips =
              laidFrom(
                Duration.ZERO,
                listOf(
                  clip(first, Size(640, 360), Duration.ZERO, 700.milliseconds),
                  clip(second, Size(480, 270), 250.milliseconds, 1_100.milliseconds),
                  clip(
                    first,
                    Size(640, 360),
                    300.milliseconds,
                    300.milliseconds + trailing,
                    ResolvedGain.constant(trailingGain, Duration.ZERO, trailing),
                  ),
                ),
              ),
          ),
        ),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = OUTPUT,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(FRAME_RATE),
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = OUTPUT,
      fill = Fill.Black,
      duration = 2_583.milliseconds,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )
  }

  internal fun clip(
    path: String,
    size: Size,
    start: Duration,
    end: Duration,
    gain: ResolvedGain = ResolvedGain.constant(1f, Duration.ZERO, end - start),
    sourceIndex: Int = 0,
    mediaDuration: Duration = 2.seconds,
    placement: ClipPlacement = ClipPlacement.Filling,
    canvasEffectIndices: List<Int> = emptyList(),
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.of(path),
      info =
        MediaInfo(
          duration = mediaDuration,
          video =
            VideoTrackInfo(
              codedSize = size,
              displaySize = size,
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
      end = end,
      effects = emptyList(),
      gain = gain,
      startsAtKeyFrame = false,
      span = TimeRange.of(Duration.ZERO, end - start),
      sourceIndex = sourceIndex,
      placement = placement,
      canvasEffectIndices = canvasEffectIndices,
    )

  internal companion object {
    val OUTPUT = Size(320, 180)
    val PHOTO = 2.seconds

    // Never opened. The lowering only asks whether the clip is a still, not what the still holds.
    val PHOTO_IMAGE = ImageSource.of("/filmstrip/does-not-exist.png")
    val PROBE_STEP = 37.milliseconds
    val PAN_FROM = NormalizedRect(0f, 0f, 0.5f, 0.5f)

    // The fixtures' own rate, which every case here encodes at unless it says otherwise.
    const val FRAME_RATE = 30

    // A slot of 40 ms, so a boundary a few milliseconds off a whole slot is plainly off the grid.
    const val GRID_RATE = 25

    // A clip that opens on a whole second and whose end lands on the same slot at GRID_RATE, so it covers none.
    val SLIVER = 10.milliseconds

    // How long an untrimmed clip of a two second fixture runs when its audio outlasts its picture.
    val OUTLASTING = 2_030.milliseconds

    /**
     * Where [time] lands on the output frame grid at [frameRate].
     */
    fun gridTime(
      time: Duration,
      frameRate: FrameRate,
    ): Duration = outputSlotTime(outputSlotOf(time, frameRate), frameRate)

    /**
     * When frame [slot] falls at [frameRate], exactly rather than rounded to a whole microsecond.
     */
    fun frameTimeOf(
      slot: Long,
      frameRate: FrameRate,
    ): Duration = (slot.toDouble() * frameRate.denominator / frameRate.numerator).seconds

    /**
     * This time as AVFoundation reads it back, once it has been rounded onto the backend's timescale.
     */
    @OptIn(ExperimentalForeignApi::class)
    fun Duration.asLaid(): Duration = toCMTime().toDuration()

    /**
     * Where this span ends, which every span the planner lays carries.
     */
    fun TimeRange.end(): Duration = checkNotNull(endExclusive) { "a laid span carries an end" }

    /**
     * Where each segment of this composition's one [mediaType] track sits on the timeline, in order.
     */
    @OptIn(ExperimentalForeignApi::class)
    fun AvComposition.segmentsOf(mediaType: String?): List<TrackSegment> {
      val track = composition.tracksWithMediaType(mediaType).single() as AVAssetTrack
      return track.segments.filterIsInstance<AVAssetTrackSegment>().map { segment ->
        segment.timeMapping.useContents {
          TrackSegment(
            start = target.start.readValue().toDuration(),
            end = CMTimeRangeGetEnd(target.readValue()).toDuration(),
            sourceStart = source.start.readValue().toDuration(),
            sourceEnd = CMTimeRangeGetEnd(source.readValue()).toDuration(),
            empty = segment.empty,
          )
        }
      }
    }

    /**
     * One segment of a composition track, read back as the timeline range it fills and the source range it plays.
     */
    class TrackSegment(
      val start: Duration,
      val end: Duration,
      val sourceStart: Duration,
      val sourceEnd: Duration,
      val empty: Boolean,
    )

    /**
     * The one track's input parameters, when this composition carries exactly one.
     */
    fun AvComposition.soleAudioParameters(): AVAudioMixInputParameters? =
      audioMix?.inputParameters?.filterIsInstance<AVAudioMixInputParameters>()?.singleOrNull()

    /**
     * The volume ramp AVFoundation holds at [time] for this track, or null where none was written.
     */
    @OptIn(ExperimentalForeignApi::class)
    fun AVAudioMixInputParameters.rampAt(time: Duration): VolumeRamp? =
      memScoped {
        val start = alloc<FloatVar>()
        val end = alloc<FloatVar>()
        val range = alloc<CMTimeRange>()
        val found =
          getVolumeRampForTime(time.toCMTime(), startVolume = start.ptr, endVolume = end.ptr, timeRange = range.ptr)
        if (!found) return@memScoped null
        VolumeRamp(
          start.value,
          end.value,
          range.start.readValue().toDuration(),
          range.duration.readValue().toDuration(),
        )
      }

    class VolumeRamp(
      val start: Float,
      val end: Float,
      val rangeStart: Duration,
      val rangeLength: Duration,
    )
  }
}
