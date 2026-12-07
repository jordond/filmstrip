package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketRead
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketWindow
import dev.jordond.filmstrip.transform.internal.negotiation.LAYER_UNSUPPORTED
import dev.jordond.filmstrip.transform.internal.negotiation.LayerAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TRANSITION_UNSUPPORTED
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.probe.OpeningRead
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration

/**
 * What only a platform encoder can answer: what it accepts, what its renderer can draw, and how to
 * drive both.
 *
 * An engine artifact implements this and hands it to [PlannedExportEngine], which owns probing,
 * caching and lowering.
 */
@InternalFilmstripApi
public interface ExportDriver {
  /**
   * Reads what this device's encoders can do.
   *
   * @return The device's encoder capabilities, cached after the first call.
   */
  public suspend fun capabilities(): DeviceCapabilities

  /**
   * Describes what this platform's effect pipeline can render, which is what a resolver advertises
   * against.
   *
   * @param outputSize The frame the composition resolved to.
   * @param hdr Whether the pipeline is keeping HDR rather than tone-mapping.
   */
  public fun renderCapabilities(
    outputSize: Size,
    hdr: Boolean,
  ): RenderCapabilities

  /**
   * Reads the sync sample at or before [cut] in [source], which is where a stream copy of a clip
   * trimmed to [cut] would have to open.
   *
   * An [OpeningRead.At] with no opening when this platform can name none, and the clip's trim then blocks the copy.
   * An [OpeningRead.Failed] when the read could not finish, which refuses the plan. Asked only for a clip whose
   * [Clip.snapWithin] leaves the answer able to change the plan, so a driver with no cheap way to read one may
   * decline by keeping the default.
   */
  public suspend fun syncSampleAtOrBefore(
    source: MediaSource,
    cut: Duration,
  ): OpeningRead = OpeningRead.At(null)

  /**
   * Lists the video packets of [window]'s source in decode order, from the sync sample its copy opens on through
   * [dev.jordond.filmstrip.transform.internal.copy.COPY_PACKET_MARGIN] past its end, for a copy that ends before its
   * source does.
   *
   * The planner counts the frames the copy writes off them before the export runs, so a read that fails refuses the
   * plan rather than the export. Null when this driver ends a copy some other way and reads no packets, which is the
   * default.
   */
  public suspend fun copyPackets(window: CopyPacketWindow): CopyPacketRead? = null

  /**
   * Why this device cannot tone map an HDR source, or null when it can.
   *
   * Read once per plan with an HDR source, so an answer that costs something to work out is only paid for there. A
   * plan that needs the tone map is refused with this as its message.
   *
   * @param sdrSources The sources drawn beside that HDR source that carry no grade of their own.
   */
  public fun toneMapLimit(sdrSources: List<MediaSource>): String? = null

  /**
   * Why this device cannot lay a solid on a kept HDR grade, or null when it can.
   *
   * Read once per plan that carries a solid on an HDR grade it could keep. A limit tone maps the grade to SDR under
   * [dev.jordond.filmstrip.export.HdrMode.Auto] and refuses the plan under
   * [dev.jordond.filmstrip.export.HdrMode.KeepHdr], with this as the start of either message.
   */
  public fun solidGradeLimit(): String? = null

  /**
   * Why this device cannot draw the transition [ask] describes, or null when it can.
   *
   * Read once per distinct ask of a plan. A plan carrying a transition this refuses is refused with it as its message.
   * The default refuses every transition, so a backend opts into the shapes it draws.
   */
  public fun transitionLimit(ask: TransitionAsk): String? = TRANSITION_UNSUPPORTED

  /**
   * Why this device cannot draw the layer [ask] describes, or null when it can.
   *
   * Read once per distinct ask of a plan. A plan carrying a layer this refuses is refused with it as its message. The
   * default refuses every layer, so a backend opts in, answering [layerLimit] for the kinds no backend draws yet.
   */
  public fun layerLimit(ask: LayerAsk): String? = LAYER_UNSUPPORTED

  /**
   * Why this device cannot draw [fill], or null when it can.
   *
   * Read once per plan that carries a [Fill.Blurred], so an answer that costs something to work out is only paid for
   * there. A plan carrying a fill this refuses is refused with it as its message.
   */
  public fun fillLimit(fill: Fill): String? = null

  /**
   * Names the render backend an unclaimed effect would have needed a resolver for.
   */
  public fun unclaimed(specId: EffectId): String

  /**
   * Runs a plan, reporting progress as it goes.
   *
   * @return A flow of status updates that ends with success or failure.
   */
  public fun export(
    resolved: ResolvedComposition,
    to: MediaSink,
  ): Flow<ExportStatus>
}
