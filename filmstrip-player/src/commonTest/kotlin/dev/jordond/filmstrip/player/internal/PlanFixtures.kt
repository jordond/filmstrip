package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import kotlinx.coroutines.Job
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal object PlanFixtures {
  const val BROKEN = "the prober threw"
  val KEEP = ExportSpec(hdr = HdrMode.KeepHdr)
  val BITRATE = ExportSpec(videoRate = VideoRate.Fixed(Bitrate.mbps(8)))
  val RATE = ExportSpec(frameRate = FrameRate.of(24))
  val CAPPED = PreviewQualityPolicy.CapHeight(360)
  val RECAPPED = PreviewQualityPolicy.CapHeight(480)
  val PLAN_LENGTH: Duration = 3.seconds
  val FRAME = Size(1280, 720)

  fun resolvedAt(
    hdr: ResolvedHdr,
    frameRate: FrameRate = FrameRate.of(30),
    tracks: List<ResolvedTrack> = emptyList(),
  ): ResolvedComposition =
    ResolvedComposition(
      tracks = tracks,
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = FRAME,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = frameRate,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = FRAME,
      fill = Fill.Solid(),
      duration = PLAN_LENGTH,
      hdr = hdr,
      hdrTransfer = null,
      path = ExportPath.Transcode,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
    )

  val EDIT =
    Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.ofPath("planned.mp4"), TimeRange.of(Duration.ZERO, 2.seconds))))),
    )
  val PARAMETERS_EDIT = Composition(tracks = EDIT.tracks, fill = Fill.Blurred())
  val OTHER_EDIT =
    Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.ofPath("other.mp4"), TimeRange.of(Duration.ZERO, 2.seconds))))),
    )
  val PLAN =
    PreviewPlan(
      resolved = resolvedAt(ResolvedHdr.ToneMap),
      info = PreviewInfo(FRAME, 1f, EffectParity.Exact, emptyList(), emptyList(), inertNotices = emptyList()),
      spec = ExportSpec(),
      layoutSize = null,
    )

  private val LAID_SOLID = MediaSource.Solid(ArgbColor.Black, 2.seconds)

  fun laidTrack(
    transitionIn: ResolvedTransition? = null,
    opens: Duration = Duration.ZERO,
  ): ResolvedTrack =
    ResolvedTrack(
      content = TrackContent.Video,
      looping = false,
      start = Duration.ZERO,
      clips =
        listOf(
          ResolvedClip(
            source = LAID_SOLID,
            info = solidMediaInfoOf(LAID_SOLID),
            start = Duration.ZERO,
            end = 2.seconds,
            effects = emptyList(),
            gain = ResolvedGain.constant(1f, Duration.ZERO, 2.seconds),
            startsAtKeyFrame = false,
            span = TimeRange.of(opens, opens + 2.seconds),
            sourceIndex = 0,
            lane = 0,
            transitionIn = transitionIn,
          ),
        ),
      layer = null,
    )

  fun planLaying(vararg tracks: ResolvedTrack): PreviewPlan =
    PreviewPlan(
      resolved = resolvedAt(ResolvedHdr.ToneMap, tracks = tracks.toList()),
      info = PLAN.info,
      spec = ExportSpec(),
      layoutSize = null,
    )

  val KEEP_PLAN =
    PreviewPlan(
      resolved = resolvedAt(ResolvedHdr.Keep),
      info = PLAN.info,
      spec = ExportSpec(),
      layoutSize = null,
    )

  val RATE_PLAN =
    PreviewPlan(
      resolved = resolvedAt(ResolvedHdr.ToneMap, FrameRate.of(24)),
      info = PLAN.info,
      spec = RATE,
      layoutSize = null,
    )
}

internal class RecordingPlanner : PreviewPlanner<PreviewPlan> {
  val asked: MutableList<Pair<Composition, PreviewQualityPolicy>> = mutableListOf()
  val specs: MutableList<ExportSpec> = mutableListOf()
  var gate: Job? = null
  var answer: () -> PlanResult<PreviewPlan, PlaybackError> = { PlanResult.Ready(PlanFixtures.PLAN) }

  override suspend fun plan(
    composition: Composition,
    policy: PreviewQualityPolicy,
    exportSpec: ExportSpec,
  ): PlanResult<PreviewPlan, PlaybackError> {
    asked += composition to policy
    specs += exportSpec
    gate?.join()
    return answer()
  }
}
