package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.transform.internal.ExportPlanner
import dev.jordond.filmstrip.transform.internal.copy.CopyPacket
import dev.jordond.filmstrip.transform.internal.geometry.MeasuredFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import kotlin.time.Duration

internal class Concession(
  val adjustment: Adjustment,
  val strictRefusal: FilmstripError,
)

internal class CodecChoice<C>(
  val codec: C,
  val fallback: Concession?,
)

/**
 * What one negotiation is asked against, the same for the first attempt and for the retry that
 * drops the effects the device cannot run.
 *
 * An engine builds one from what it read about the sources and the device, and hands it to [ExportPlanner.negotiate]
 * through its own planner.
 *
 * @property spec What the export is asked for.
 * @property device What this device's encoders can do.
 * @property infos What each source the composition names turned out to be.
 * @property openings Where a stream copy of each source could open, which is the sync sample at or before that clip's
 * cut. A source with no entry names none, and a trim over it blocks the copy.
 * @property layoutSize The output frame text is laid out against, for a caller planning a frame smaller than the one an
 * export writes. Null lays text out against the frame the negotiation settles on, which is what an export does.
 * @property grade The grade this negotiation takes as settled, which a preview reads off the export it stands in for
 * through [dev.jordond.filmstrip.transform.internal.ExportPlanner.exportGradeOf]. Null settles it from [spec], which is
 * what an export does.
 * @property copyPackets The copied clip's video packets in decode order over the window
 * [ExportPlanner.copyPacketWindowOf] names, for an engine that counts a copy ending before its source does by them.
 * Packets with no presentation times block the copy with [CopyBlocker.SourceUntimed]. Null blocks nothing.
 * @property previewClock The clock of the preview this negotiation lowers for, handed to every effect it resolves.
 * Null for an export, a thumbnail and a preview that cannot draw a held frame again.
 * @property undecodable The refusal of each source in [infos] whose video has no decoder here. The negotiation raises
 * one only when the plan decodes that video or writes no file, and a stream copy never decodes it.
 */
@InternalFilmstripApi
public class Ask(
  public val spec: ExportSpec,
  public val device: DeviceCapabilities,
  public val infos: Map<MediaSource, MediaInfo>,
  public val openings: Map<MediaSource, Duration> = emptyMap(),
  public val layoutSize: Size? = null,
  public val grade: ResolvedHdr? = null,
  public val copyPackets: List<CopyPacket>? = null,
  public val previewClock: PreviewClock? = null,
  public val undecodable: Map<MediaSource, FilmstripError>,
) {
  internal val writesNoFile: Boolean get() = grade != null
}

internal class Framing(
  val firstClip: Clip,
  val firstVideo: VideoTrackInfo,
  val framedByStill: Boolean,
  val compositionGeometry: List<EffectSpec>,
  val compositionInputSize: Size,
  val natural: MeasuredFrame,
  val heightPx: Int?,
  val requested: MeasuredFrame,
) {
  val requestedSize: Size get() = requested.size

  val naturalSize: Size get() = natural.size
}

internal class Grade(
  val sourceIsHdr: Boolean,
  val gradesAgree: Boolean,
  val hdr: ResolvedHdr,
  val hdrTransfer: HdrTransfer?,
  val encodesHdr: Boolean,
  val path: ExportPath,
  val copyBlockedBy: List<CopyBlocker>,
  val copyOpensAt: Duration?,
  val copyContainer: Container?,
  val sdrForcedBy: List<EffectId> = emptyList(),
  val solidLimit: String? = null,
)

internal class Encoding(
  val video: CodecChoice<VideoCodec>,
  val encoder: VideoEncoderCapability?,
  val ceiling: Size?,
  val overCeiling: Boolean,
  val outputSize: Size,
  val layoutFrame: Size,
  val target: LoweringTarget,
  val bitrate: Bitrate?,
  val bitrateClamp: Concession?,
  val keyFrameSpacing: Int? = null,
  val floor: Size? = null,
  val underFloor: Boolean = false,
)

internal class Timeline(
  val duration: Duration,
  val tracks: List<ResolvedTrack>,
  val lowered: List<LoweredEffect>,
  val loweredAudio: List<LoweredAudioEffect>,
  val degraded: List<Pair<EffectId, String>> = emptyList(),
) {
  val span: TimeRange = TimeRange.of(Duration.ZERO, duration)
}

internal sealed interface Phase<out T> {
  class Next<T>(
    val value: T,
  ) : Phase<T>

  class Refused(
    val error: FilmstripError,
  ) : Phase<Nothing>
}

internal inline fun <T> Phase<T>.orElse(refuse: (FilmstripError) -> Nothing): T =
  when (this) {
    is Phase.Next -> value
    is Phase.Refused -> refuse(error)
  }
