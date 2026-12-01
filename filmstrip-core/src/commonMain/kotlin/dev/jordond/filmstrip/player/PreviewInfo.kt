package dev.jordond.filmstrip.player

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.ParityNote
import dev.jordond.filmstrip.export.InertNotice
import dev.jordond.filmstrip.geometry.Size

/**
 * What the preview is actually delivering, while the user is watching.
 *
 * Only filmstrip builds one. A test makes its own with `testPreviewInfo` from `filmstrip-testing`.
 *
 * @property outputSize The frame size the composition outputs, before any preview-only downscale.
 *   Size the preview surface to this aspect rather than to the source's: the effect pipeline
 *   preserves the composition's aspect and lets the surface letterbox, so a container whose ratio
 *   does not match turns mostly black once effects are switched on. It is the composition's own frame, as
 *   `ExportSpec.heightPx` reads it: the frame its [dev.jordond.filmstrip.edit.OutputFrame] sets, then the composition's
 *   geometry, so an `OutputFrame.Fixed` gives one size whichever clip is first. An export may write a frame a pixel or
 *   two off it, after its height cap and its encoder's size alignment.
 * @property renderScale The preview's resolution as a fraction of the export's, `1f` when they
 *   match. Every scale-dependent parameter normalises against this.
 * @property parity The weakest [EffectParity] across the composition's effects.
 * @property parityNotes The per-effect detail behind [parity].
 * @property fidelity Per-property trust. Mostly static, though smoothness moves with load.
 * @property inertNotices Every part of the composition that renders nothing and so was left out, the same list the
 * export plan for this composition carries.
 */
@Poko
public class PreviewInfo
  @InternalFilmstripApi
  constructor(
    public val outputSize: Size,
    public val renderScale: Float,
    public val parity: EffectParity,
    public val parityNotes: List<ParityNote>,
    public val fidelity: List<FidelityNote>,
    public val inertNotices: List<InertNotice>,
  )

/**
 * How hard the preview may work.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public sealed interface PreviewQualityPolicy {
  /**
   * Render at the composition's full output size.
   */
  public data object Full : PreviewQualityPolicy

  /**
   * Render no taller than [heightPx], reporting the resulting scale in [PreviewInfo.renderScale].
   *
   * Scale-dependent parameters still normalise correctly. Perceptual sharpness does not, so read
   * [PreviewInfo.renderScale] before judging detail.
   *
   * A cap at or above the composition's own output height renders at that height, since a preview
   * is never scaled up.
   *
   * @property heightPx The tallest the preview may render, in pixels. At least one.
   * @throws IllegalArgumentException when [heightPx] is below one.
   */
  @Poko
  public class CapHeight(
    public val heightPx: Int,
  ) : PreviewQualityPolicy {
    init {
      require(heightPx > 0) { "A preview height cap has to be at least one pixel, got $heightPx." }
    }
  }
}

/**
 * How exact a seek needs to be.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class SeekAccuracy {
  /**
   * Land on the requested frame. Decodes from the preceding sync sample, which can be dozens of
   * frames.
   */
  Exact,

  /**
   * Land on a frame near the requested one, before or after it, within the backend's own tolerance. Cheaper than
   * [Exact], and the right choice while a finger is moving.
   *
   * The seek reports the slot of the frame it shows in [PlaybackEvent.SeekCompleted.position], not the time it was
   * asked for. That frame may sit either side of the request, as far as the backend's own tolerance allows.
   *
   * Android does not reach it. media3's player takes no seek tolerance of any kind, so a relaxed
   * seek there lands on the requested frame and costs what an exact one costs.
   *
   * The desktop does not reach it either. Its frames arrive on a pipe that carries no timestamps,
   * so a seek that landed anywhere but where it was asked has no way to say where, and both the
   * completion and a read-back frame's presentation time would name a frame nobody rendered. It
   * bounds the cost of a scrub by waiting for the finger to settle instead.
   */
  Nearest,
}

/**
 * A backend ability that may or may not be present on this device.
 *
 * Query it through [PlayerFeatures.supports] rather than assuming a platform floor. A UI that
 * assumes a feature is always there appears frozen where it is missing, instead of degrading.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface PlayerFeature {
  /**
   * Parameter changes redraw the paused frame at finger speed.
   *
   * False means a change made while paused becomes visible on the next decoded frame, so a host can
   * degrade gracefully and show a crop box outline without live pixel feedback.
   */
  public data object LiveParameterRedraw : PlayerFeature

  /**
   * The preview can display HDR without tone-mapping.
   */
  public data object HdrPreview : PlayerFeature

  /**
   * Stepping by whole frames is supported.
   */
  public data object FrameStepping : PlayerFeature

  /**
   * The transport can run a picture search at a signed rate. See [PlayerTransport.beginShuttle].
   */
  public data object Shuttle : PlayerFeature

  /**
   * Rendered preview frames can be read back. See [PreviewFrameReadback].
   */
  public data object FrameReadback : PlayerFeature

  /**
   * Monitor volume set through [VideoPlayer.setVolume] is audible.
   */
  public data object AudioMonitoring : PlayerFeature

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [PlayerFeature]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : PlayerFeature

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<PlayerFeature> =
      listOf(LiveParameterRedraw, HdrPreview, FrameStepping, Shuttle, FrameReadback, AudioMonitoring)
  }
}

/**
 * Which [PlayerFeature] values this backend actually has.
 */
public class PlayerFeatures
  @InternalFilmstripApi
  constructor(
    private val supported: Set<PlayerFeature>,
  ) {
    /**
     * Checks for one feature.
     *
     * @return true when [feature] is available on this device.
     */
    public fun supports(feature: PlayerFeature): Boolean = feature in supported

    /**
     * Lists what this backend has, for diagnostics.
     *
     * @return every supported feature.
     */
    public fun all(): Set<PlayerFeature> = supported

    override fun toString(): String = "PlayerFeatures($supported)"
  }
