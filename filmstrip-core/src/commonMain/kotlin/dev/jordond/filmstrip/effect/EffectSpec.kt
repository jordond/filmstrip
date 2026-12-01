package dev.jordond.filmstrip.effect

/**
 * A declaration of an effect: pure data describing intent rather than realization.
 *
 * Contains no platform types and no rendering logic. An [EffectResolver] turns one spec into a
 * platform object, once per pipeline.
 *
 * Implementations must carry a stable [id], which is what names the effect in a plan and in the
 * canonical pipeline order.
 *
 * Implementations must also compare by value, which a `data class` or `@Poko` gives for free.
 * filmstrip decides whether a composition changed, and whether a cached thumbnail is still good,
 * by comparing specs. An implementation left on identity equality reports every rebuilt edit as
 * different, so setting an equal composition rebuilds the graph and every thumbnail cache key
 * changes.
 */
public interface EffectSpec {
  /**
   * Stable identifier, used for pipeline ordering and diagnostics.
   *
   * It is the same for every instance of one kind of effect.
   */
  public val id: EffectId

  /**
   * Where in the pipeline this effect runs.
   *
   * Stages run in enum order, and effects within a stage run in a fixed rank filmstrip owns, so
   * call order is ignored. Defaults to [EffectStage.Color]. An effect that belongs elsewhere places
   * itself by overriding this, and lands at the end of that stage.
   */
  public val stage: EffectStage
    get() = EffectStage.Color

  /**
   * Which scopes this effect may be declared in.
   *
   * Defaults to [EffectScope.Everywhere], which is where almost every effect belongs. An effect
   * whose result depends on where a frame sits inside the run it is drawn over declares
   * [EffectScope.ClipOnly] by overriding this one line, and a plan refuses it by name anywhere
   * else.
   */
  public val scope: EffectScope
    get() = EffectScope.Everywhere

  /**
   * Whether this effect needs SDR frames to run on.
   *
   * Defaults to `false`. When an effect that survives into the export says `true`, an HDR source tone maps to SDR
   * instead of keeping its grade. `HdrMode.Auto` reports that as a concession naming the effect, and `HdrMode.KeepHdr`
   * is refused by name.
   */
  public val requiresSdr: Boolean
    get() = false

  /**
   * Whether this effect leaves every pixel as it was, as configured.
   *
   * Defaults to `false`. When `true` the planner takes the effect out of the edit before anything is negotiated, so no
   * backend is handed it, and lists it on the plan's inert notices.
   */
  public val isInert: Boolean
    get() = false

  /**
   * Whether this effect runs ahead of the overlays in [EffectStage.Composite].
   *
   * Defaults to `false`. When `true` the effect runs over the fill and under every overlay at the same scope. Outside
   * [EffectStage.Composite] it changes nothing.
   */
  public val beneathOverlays: Boolean
    get() = false

  /**
   * Whether a preview keeps drawing this effect while its picture stands still.
   *
   * Defaults to `false`. When `true` a preview that can draw a held frame again does so at the composition's frame
   * rate while it is paused, and hands this effect's resolver an [Attributes.previewClock] to draw from. An export
   * is never affected.
   */
  public val redrawsWhileHeld: Boolean
    get() = false
}

/**
 * Where an effect may be declared.
 *
 * A track effect is lowered by fanning it onto every clip under the track, and a composition-level
 * geometry effect is fanned the same way on a backend that has no composition-wide geometry pass.
 * An effect that reads the time a frame sits at within its span therefore sees a span of its own on
 * each clip rather than one across the track, which is a different picture on backends that fan and
 * on backends that do not.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class EffectScope {
  /**
   * Valid at clip, track and composition scope.
   */
  Everywhere,

  /**
   * Valid on a clip alone.
   */
  ClipOnly,
}

/**
 * The fixed pipeline stages, in execution order.
 *
 * Filmstrip owns the order, so the same edit produces the same pipeline on both platforms.
 * [Geometry] has finished before [Composite] starts, which is what makes normalised coordinates well-defined.
 *
 * A composition-scope effect always runs on the composed frame before the fill is painted into any
 * region that frame does not cover, so a solid bar or a timeline gap keeps exactly the color it was
 * given. A blurred background is made of the clip's own pixels rather than a named color, so it
 * carries the same grade the frame does.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class EffectStage {
  /**
   * Rotate, flip, crop, scale. The output frame is decided here, and nothing later changes it.
   */
  Geometry,

  /**
   * Per-pixel color, independent of position. Ranked to fuse into as few GPU passes as possible.
   */
  Color,

  /**
   * Effects that read neighbouring pixels or depend on position. Runs after [Color] so a grade applies to sharp
   * pixels, and under every overlay at the same scope.
   */
  Spatial,

  /**
   * Background and overlays. Normalised coordinates here are fractions of the frame [Geometry] produced.
   */
  Composite,
}

/**
 * The identifiers of filmstrip's built-in effects.
 *
 * They are part of the public contract and do not change, so anything that reads an id, like the
 * canonical pipeline order, keeps matching across releases.
 */
public object EffectIds {
  public val ROTATE: EffectId = EffectId("filmstrip.rotate")
  public val FLIP: EffectId = EffectId("filmstrip.flip")
  public val CROP: EffectId = EffectId("filmstrip.crop")
  public val CROP_RECT: EffectId = EffectId("filmstrip.cropRect")
  public val KEN_BURNS: EffectId = EffectId("filmstrip.kenBurns")
  public val SCALE: EffectId = EffectId("filmstrip.scale")
  public val BRIGHTNESS: EffectId = EffectId("filmstrip.brightness")
  public val RGB_ADJUSTMENT: EffectId = EffectId("filmstrip.rgbAdjustment")
  public val CONTRAST: EffectId = EffectId("filmstrip.contrast")
  public val SATURATION: EffectId = EffectId("filmstrip.saturation")
  public val HUE_ROTATE: EffectId = EffectId("filmstrip.hueRotate")
  public val SEPIA: EffectId = EffectId("filmstrip.sepia")
  public val INVERT: EffectId = EffectId("filmstrip.invert")
  public val COLOR_MATRIX: EffectId = EffectId("filmstrip.colorMatrix")
  public val GAUSSIAN_BLUR: EffectId = EffectId("filmstrip.gaussianBlur")
  public val VIGNETTE: EffectId = EffectId("filmstrip.vignette")
  public val IMAGE_OVERLAY: EffectId = EffectId("filmstrip.imageOverlay")
  public val TEXT_OVERLAY: EffectId = EffectId("filmstrip.textOverlay")
}

/**
 * Sorts [effects] into the canonical pipeline order.
 *
 * Effects sort by stage, then by filmstrip's rank within that stage, then by the order they were
 * declared. Anything without a rank lands after the ranked effects in its stage, so a third-party
 * effect's position is stable without a priority number. Within [EffectStage.Composite] an effect
 * that declares [EffectSpec.beneathOverlays] sorts ahead of every rank.
 *
 * @param effects the effects as they were declared.
 * @return the effects in the order the pipeline runs them.
 */
public fun canonicalOrder(effects: List<EffectSpec>): List<EffectSpec> =
  effects
    .withIndex()
    .sortedWith(
      compareBy(
        { (_, spec) -> spec.stage.ordinal },
        { (_, spec) -> if (spec.stage == EffectStage.Composite && spec.beneathOverlays) 0 else 1 },
        { (_, spec) -> CANONICAL_RANK[spec.id] ?: UNRANKED },
        { (index, _) -> index },
      ),
    ).map { it.value }

// Rank within a stage. Ids with no entry sort after every ranked one. Rotate runs before crop so the
// corners rotation adds can be cropped away, a pan runs after crop so it travels inside the framing
// the crop chose, and scale is last because it sets the output size. Color matrices do not commute,
// so the color stage runs exposure first, contrast on the exposed frame, the hue and tone changes
// on that, and a caller's own matrix last as the look the rest was graded for. A vignette runs after a blur so its
// falloff stays the shape it was given.
private val CANONICAL_RANK: Map<EffectId, Int> =
  mapOf(
    EffectIds.ROTATE to 0,
    EffectIds.FLIP to 1,
    EffectIds.CROP to 2,
    EffectIds.CROP_RECT to 2,
    EffectIds.KEN_BURNS to 3,
    EffectIds.SCALE to 4,
    EffectIds.BRIGHTNESS to 0,
    EffectIds.RGB_ADJUSTMENT to 1,
    EffectIds.CONTRAST to 2,
    EffectIds.SATURATION to 3,
    EffectIds.HUE_ROTATE to 4,
    EffectIds.SEPIA to 5,
    EffectIds.INVERT to 6,
    EffectIds.COLOR_MATRIX to 7,
    EffectIds.GAUSSIAN_BLUR to 0,
    EffectIds.VIGNETTE to 1,
    EffectIds.IMAGE_OVERLAY to 0,
    EffectIds.TEXT_OVERLAY to 1,
  )

private const val UNRANKED = Int.MAX_VALUE
