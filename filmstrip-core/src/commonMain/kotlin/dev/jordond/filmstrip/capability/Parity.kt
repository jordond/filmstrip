package dev.jordond.filmstrip.capability

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.EffectId

/**
 * How faithfully the preview reproduces the export, for one effect.
 *
 * Every effect filmstrip applies is one of these two. An effect that renders on only one of the two
 * paths is refused at plan time with [FilmstripError.UnpreviewableEffect] rather than classified here.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class EffectParity {
  /**
   * Preview and export produce the same pixels, within codec noise.
   *
   * Always exact: geometry (crop rect, rotation, output frame size, letterbox bars, overlay
   * position, scale and anchor), timing (trim points, concatenation boundaries, total duration),
   * presence and absence (mute, track selection, which overlays are drawn), and text layout (line
   * breaks, metrics, measured extent). If any of those differ, that is a bug in filmstrip.
   *
   * This is preview against export on one platform. Android and Apple can still differ from each
   * other, which is reported as [FilmstripError.PlatformEffectAsymmetry].
   */
  Exact,

  /**
   * Both paths render it, with a bounded, measured divergence named in [ParityNote.message].
   *
   * Color delta from decoder range and matrix handling, a cheaper preview resampling filter, or
   * glyph antialiasing on a downscaled overlay texture. For text, only glyph antialiasing is in
   * this class: line breaking, metrics and measured extent are [Exact].
   */
  Approximate,
}

/**
 * Why an effect is not [EffectParity.Exact].
 *
 * Only filmstrip builds one. A test makes its own with `testParityNote` from `filmstrip-testing`.
 *
 * @property specId The id of the effect this note is about.
 * @property parity The effect's parity.
 * @property message What the divergence is, in human-readable form.
 */
@Poko
public class ParityNote
  @InternalFilmstripApi
  constructor(
    public val specId: EffectId,
    public val parity: EffectParity,
    public val message: String,
  )

/**
 * How much information the preview carries about one observable property of the output.
 *
 * Distinct from [EffectParity]: that describes an effect, this describes an [OutputProperty]. An
 * effect can be [EffectParity.Exact] while [OutputProperty.EncoderArtifacts] is [NotPreviewable].
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class PreviewFidelity {
  /**
   * The preview is authoritative for this property.
   */
  Exact,

  /**
   * Bounded and measured divergence. Trust the intent, not the last few percent of detail.
   */
  Approximate,

  /**
   * The preview carries no reliable information about this property.
   *
   * Judge it from a short test export instead.
   */
  NotPreviewable,
}

/**
 * An observable characteristic of the output, which the preview may or may not carry information
 * about.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface OutputProperty {
  /**
   * Crop, aspect, letterbox geometry, output frame size.
   */
  public data object Framing : OutputProperty

  /**
   * Trim points, clip boundaries, total duration.
   */
  public data object Timing : OutputProperty

  /**
   * Where overlays land, at what scale and rotation.
   */
  public data object OverlayPlacement : OutputProperty

  /**
   * Line breaks, metrics, measured extent.
   */
  public data object TextLayout : OutputProperty

  /**
   * Grade, range and matrix handling.
   */
  public data object Color : OutputProperty

  /**
   * Resampling detail on downscale.
   */
  public data object Sharpness : OutputProperty

  /**
   * Glyph edges on a downscaled overlay texture.
   */
  public data object TextAntialiasing : OutputProperty

  /**
   * Quantisation, banding, blocking, group-of-pictures structure.
   */
  public data object EncoderArtifacts : OutputProperty

  /**
   * How HDR looks, which depends on the display rather than on the file.
   */
  public data object HdrAppearance : OutputProperty

  /**
   * Whether frames arrive on time. A dropped preview frame is not an exported one.
   */
  public data object Smoothness : OutputProperty

  /**
   * Clicks or gaps at a clip boundary, which the export normalises away and the preview may not.
   */
  public data object AudioContinuity : OutputProperty

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [OutputProperty]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : OutputProperty

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<OutputProperty> =
      listOf(
        Framing,
        Timing,
        OverlayPlacement,
        TextLayout,
        Color,
        Sharpness,
        TextAntialiasing,
        EncoderArtifacts,
        HdrAppearance,
        Smoothness,
        AudioContinuity,
      )
  }
}

/**
 * How much to trust the preview for one [OutputProperty], and why.
 *
 * Only filmstrip builds one. A test makes its own with `testFidelityNote` from `filmstrip-testing`.
 *
 * @property property The characteristic of the output this note is about.
 * @property fidelity How much the preview says about that characteristic.
 * @property message Why, in human-readable form.
 */
@Poko
public class FidelityNote
  @InternalFilmstripApi
  constructor(
    public val property: OutputProperty,
    public val fidelity: PreviewFidelity,
    public val message: String,
  )
