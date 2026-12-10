package dev.jordond.filmstrip.media3.internal.route

import androidx.media3.common.Effect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.UnwrappedEffects
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.toMedia3
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.geometry.ClipPlacement
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration

@OptIn(ExperimentalFilmstripApi::class)
internal object LanePlans {
  const val WIDTH = 320
  const val HEIGHT = 180
  val FRAME = Size(WIDTH, HEIGHT)
  val RATE = FrameRate.of(30)
  val EASING = Easing.EaseInOut
  val FIRST = 0L..29L
  val SECOND = 18L..47L
  val THIRD = 36L..65L
  const val SECOND_ALONE = 32L

  fun ResolvedComposition.lowered(reads: Media3ClipReads = Media3ClipReads.None): Composition =
    toMedia3(
      UnwrappedEffects,
      reads,
      ownsAudioSpeed = true,
      exactLengths = true,
      writesEverySlot = true,
      route = Media3Route.TwoInput,
      sdkInt = MEDIA3_TWO_LANE_MIN_SDK,
    )

  fun EditedMediaItem.videoEffects(): List<Effect> = effects.videoEffects

  fun LaneWindow.quarters(): List<Long> {
    val count = slots.last - slots.first + 1
    return listOf(count / 4, count / 2, count * 3 / 4).map { slots.first + it - 1 }
  }

  fun LaneWindow.middle(): Long = slots.first + (slots.last - slots.first + 1) / 2 - 1

  fun extentFrom(from: TransitionEdge): Int =
    if (from == TransitionEdge.Top || from == TransitionEdge.Bottom) HEIGHT else WIDTH

  fun lowered(
    route: Media3Route,
    kind: TransitionKind,
  ): Composition =
    planOf(clips(kind)).toMedia3(
      UnwrappedEffects,
      Media3ClipReads.None,
      ownsAudioSpeed = true,
      exactLengths = true,
      route = route,
    )

  fun settingsOf(
    kind: TransitionKind,
    transfer: HdrTransfer? = null,
  ): LaneCompositorSettings = planOf(clips(kind), transfer).laneCompositorSettings().shouldNotBeNull()

  fun clips(kind: TransitionKind): List<ResolvedClip> =
    listOf(
      clip(FIRST, lane = 0),
      clip(SECOND, lane = 1, transitionIn = edge(kind, SECOND.first..FIRST.last, 0)),
      clip(THIRD, lane = 0, transitionIn = edge(kind, THIRD.first..SECOND.last, 1)),
    )

  fun edge(
    kind: TransitionKind,
    slots: LongRange,
    partner: Int = 0,
    colour: Boolean = false,
    beneath: Boolean = false,
  ) = ResolvedTransition(
    kind = kind,
    window = TimeRange.of(outputSlotTime(slots.first, RATE), outputSlotTime(slots.last + 1, RATE)),
    slots = slots,
    easing = EASING,
    partner =
      when {
        beneath -> TransitionPartner.Beneath
        colour -> TransitionPartner.Colour(ArgbColor.Black)
        else -> TransitionPartner.Clip(partner)
      },
  )

  fun clip(
    slots: LongRange,
    lane: Int,
    transitionIn: ResolvedTransition? = null,
    transitionOut: ResolvedTransition? = null,
    display: Size = FRAME,
    placement: ClipPlacement = ClipPlacement.Filling,
    still: Boolean = false,
  ): ResolvedClip {
    val span = TimeRange.of(outputSlotTime(slots.first, RATE), outputSlotTime(slots.last + 1, RATE))
    outputSlotsOf(span, RATE) shouldBe slots
    val length = checkNotNull(span.duration)
    return ResolvedClip(
      source =
        if (still) {
          MediaSource.Image(
            ImageSource.ofPath("/fixtures/still.png"),
            length,
          )
        } else {
          MediaSource.ofPath("clip.mp4")
        },
      info =
        if (still) {
          imageMediaInfoOf(FRAME, EXIF_ORIENTATION_NORMAL, "png", length)
        } else {
          MediaInfo(
            duration = length,
            video =
              VideoTrackInfo(
                codedSize = Size(WIDTH, HEIGHT),
                displaySize = display,
                rotationDegrees = 0,
                pixelAspectRatio = 1f,
                frameRate = RATE,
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
        },
      start = Duration.ZERO,
      end = length,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, length),
      startsAtKeyFrame = false,
      span = span,
      sourceIndex = 0,
      lane = lane,
      transitionIn = transitionIn,
      transitionOut = transitionOut,
      placement = placement,
    )
  }

  fun layerTrack(
    opacity: Float,
    slots: LongRange = SECOND,
    still: Boolean = false,
  ): ResolvedTrack =
    ResolvedTrack(
      content = TrackContent.Video,
      looping = false,
      start = outputSlotTime(slots.first, RATE),
      clips = listOf(clip(slots, lane = 0, still = still)),
      layer = ResolvedLayer(NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f), opacity),
    )

  fun edgedLayerTrack(
    opacity: Float,
    clips: List<ResolvedClip>,
    looping: Boolean = false,
  ): ResolvedTrack =
    ResolvedTrack(
      content = TrackContent.Video,
      looping = looping,
      start = clips.first().span.start,
      clips = clips,
      layer = ResolvedLayer(NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f), opacity),
    )

  fun audioTrack(slots: LongRange = FIRST): ResolvedTrack =
    ResolvedTrack(
      content = TrackContent.Audio,
      looping = false,
      start = Duration.ZERO,
      clips = listOf(clip(slots, lane = 0)),
      layer = null,
    )

  fun planOf(
    clips: List<ResolvedClip>,
    transfer: HdrTransfer? = null,
    layers: List<ResolvedTrack> = emptyList(),
    audio: Boolean = false,
    primaryContent: TrackContent = TrackContent.Video,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = primaryContent,
            looping = false,
            start = Duration.ZERO,
            clips = clips,
            layer = null,
          ),
        ) + layers,
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = Size(WIDTH, HEIGHT),
          videoCodec = VideoCodec.H264,
          audioCodec = if (audio) AudioCodec.Aac else AudioCodec.None,
          bitrate = null,
          frameRate = RATE,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = Size(WIDTH, HEIGHT),
      fill = Fill.Black,
      duration = (clips + layers.flatMap { it.clips }).maxOf { checkNotNull(it.span.endExclusive) },
      hdr = ResolvedHdr.Keep,
      hdrTransfer = transfer,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )
}
