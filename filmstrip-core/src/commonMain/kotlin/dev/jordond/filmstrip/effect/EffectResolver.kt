package dev.jordond.filmstrip.effect

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition

/**
 * Realizes an [EffectSpec] as something the current platform can render.
 *
 * Return `null` to decline a spec and the next resolver is asked. Return
 * [EffectResolution.Unsupported] to claim a spec and refuse it, which ends the chain so a later
 * resolver cannot substitute a different rendering.
 *
 * Registered on [dev.jordond.filmstrip.FilmstripBuilder] through
 * [dev.jordond.filmstrip.FilmstripBuilder.addEffectResolver] and asked newest registration first:
 * the first resolver to return a non-null result wins. Export engines are the same shape, registered through
 * [dev.jordond.filmstrip.FilmstripBuilder.addExportEngineFactory]. A third-party render backend is
 * written the same way filmstrip's own are: an extension function on `FilmstripBuilder` that
 * registers a resolver, an export engine factory, or both. The four built-in export engines are
 * ordinary instances of that pattern, so registering one after them makes it win.
 *
 * Implementations are called once per pipeline and must return a fresh platform object each time.
 * Share the spec, not the platform object it resolves to.
 */
public fun interface EffectResolver {
  /**
   * Realises [spec], or declines it.
   *
   * @param capabilities what this device can render, right now.
   * @param attributes cross-cutting facts the pipeline already resolved, such as the output frame size every
   * normalized parameter is measured against.
   * @return `null` to pass to the next resolver, or a resolution that claims the spec.
   */
  public fun resolve(
    spec: EffectSpec,
    capabilities: RenderCapabilities,
    attributes: Attributes,
  ): EffectResolution?

  /**
   * Gets ready to resolve the effects in [composition], before any of them is asked for.
   *
   * Every export engine calls this before each negotiation of [composition], so work a platform can
   * only do asynchronously, such as decoding an overlay image in a browser, is done by the time
   * [resolve] needs it. An engine runs one negotiation at a time, so what this reads stays the negotiation's own, and
   * this must not start another negotiation on the engine calling it. The default does nothing.
   */
  public suspend fun prepare(composition: Composition) {}
}

/**
 * The outcome of asking one resolver to realize one spec.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public sealed interface EffectResolution {
  /**
   * Realised exactly as declared.
   *
   * @property effect The platform object to render with.
   */
  @Poko
  public class Resolved(
    public val effect: PlatformEffect,
  ) : EffectResolution

  /**
   * Realised, but not exactly as declared.
   *
   * The caller decides whether that is acceptable, and `plan()` surfaces it before any long-running
   * work starts.
   *
   * The resolution keeps its own copy of the causes, so changing the list passed in afterwards does not reach it.
   *
   * @property effect The platform object to render with.
   * @property causes Everything that was given up, in the order the causes apply. Never empty.
   * @throws IllegalArgumentException when [causes] is empty.
   */
  public class Degraded(
    public val effect: PlatformEffect,
    causes: List<Degradation>,
  ) : EffectResolution {
    public val causes: List<Degradation> = causes.toList()

    init {
      require(this.causes.isNotEmpty()) { "A degraded resolution needs at least one cause" }
    }

    override fun equals(other: Any?): Boolean =
      this === other || (other is Degraded && effect == other.effect && causes == other.causes)

    override fun hashCode(): Int = 31 * effect.hashCode() + causes.hashCode()

    override fun toString(): String = "Degraded(effect=$effect, causes=$causes)"
  }

  /**
   * This resolver owns the spec but cannot realize it here. Ends the chain for this spec.
   *
   * @property specId The [EffectSpec.id] that was refused.
   * @property message A human-readable description, safe to show and unsuitable for parsing.
   */
  @Poko
  public class Unsupported(
    public val specId: EffectId,
    public val message: String,
  ) : EffectResolution

  /**
   * The spec could not be resolved because a platform read it needs failed, such as a picture decode stopped at its
   * deadline. Ends the chain for this spec.
   *
   * The failure says nothing about whether the platform can realize the spec, so a later call may succeed. The export
   * is refused with [error], and dropping unsupported effects never drops this one.
   *
   * @property error The error the export is refused with.
   */
  @Poko
  public class Failed(
    public val error: FilmstripError,
  ) : EffectResolution
}

/**
 * One way an [EffectResolution.Degraded] differs from what was declared.
 *
 * @property reason What was given up.
 * @property message A human-readable description, safe to show and unsuitable for parsing.
 */
@Poko
public class Degradation(
  public val reason: DegradationReason,
  public val message: String,
)

/**
 * Why a resolution is [EffectResolution.Degraded] rather than exact.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface DegradationReason {
  /**
   * Reduced numeric precision, such as fp16 where fp32 was asked for.
   */
  public data object PrecisionReduced : DegradationReason

  /**
   * A different algorithm with the same intent, such as a separable blur for a true Gaussian.
   */
  public data object ApproximateAlgorithm : DegradationReason

  /**
   * Clamped to the platform's maximum texture size.
   */
  public data object ResolutionClamped : DegradationReason

  /**
   * Converted between color spaces, including HDR tone-mapped to SDR.
   */
  public data object ColorSpaceConverted : DegradationReason

  /**
   * No GPU path was available and a CPU implementation was substituted.
   */
  public data object SoftwareFallback : DegradationReason

  /**
   * A cheaper kernel was chosen to hold the preview's frame budget. Preview only.
   */
  public data object RealtimeApproximation : DegradationReason

  /**
   * The alpha a picture's file carries was not read, so the picture draws opaque. The color still lands as the file
   * stores it.
   */
  public data object AlphaDiscarded : DegradationReason

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [DegradationReason]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : DegradationReason

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<DegradationReason> =
      listOf(
        PrecisionReduced,
        ApproximateAlgorithm,
        ResolutionClamped,
        ColorSpaceConverted,
        SoftwareFallback,
        RealtimeApproximation,
        AlphaDiscarded,
      )
  }
}
