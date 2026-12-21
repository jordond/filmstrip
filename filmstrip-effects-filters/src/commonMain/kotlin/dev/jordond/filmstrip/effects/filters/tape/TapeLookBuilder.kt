package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.edit.EffectsBuilder
import dev.jordond.filmstrip.edit.FilmstripDsl
import dev.jordond.filmstrip.effects.filters.camcorder.Camcorder
import dev.jordond.filmstrip.effects.filters.camcorder.CamcorderBuilder
import dev.jordond.filmstrip.effects.filters.vhs.TapeClock
import dev.jordond.filmstrip.effects.filters.vhs.Tracking
import dev.jordond.filmstrip.effects.filters.vhs.TrackingBuilder
import dev.jordond.filmstrip.effects.filters.vhs.TrackingSettle
import dev.jordond.filmstrip.motion.Easing
import kotlin.time.Duration

/**
 * Describes what every [TapeLook] has. Each value starts at the one the look uses unless it is given one.
 */
@FilmstripDsl
public abstract class TapeLookBuilder internal constructor(
  private val format: String,
) {
  internal var intensity: Float = 1f
  internal var seed: Int = TapeLook.DEFAULT_SEED
  internal var tracking: Tracking = Tracking.Events()
  internal var clock: TapeClock = TapeClock.Composition
  internal var settle: TapeSettle? = null
  internal var motionBlur: Float = 1f

  /**
   * Sets how strong the look is, from `0f` which leaves the frame alone to `1f`.
   */
  public fun intensity(intensity: Float): TapeLookBuilder = apply { this.intensity = intensity }

  /**
   * Sets the seed, which picks the pattern of noise and events. Equal seeds draw the same tape.
   */
  public fun seed(seed: Int): TapeLookBuilder = apply { this.seed = seed }

  /**
   * Sets the band of mistracked tape, such as [Tracking.Off]. [events] and [rolling] set it too.
   */
  public fun tracking(tracking: Tracking): TapeLookBuilder = apply { this.tracking = tracking }

  /**
   * Sets what the pattern moves with in a preview. [TapeClock.Wall] keeps it moving while paused.
   */
  public fun clock(clock: TapeClock): TapeLookBuilder = apply { this.clock = clock }

  /**
   * Sets how the look eases to its intensity from another strength, or null to start at it.
   */
  public fun settle(settle: TapeSettle?): TapeLookBuilder = apply { this.settle = settle }

  /**
   * Sets how far moving footage smears along its motion, from `0f` which keeps every frame sharp to `1f`.
   */
  public fun motionBlur(motionBlur: Float): TapeLookBuilder = apply { this.motionBlur = motionBlur }

  internal var camcorder: Camcorder? = null
    private set

  /**
   * Records a [Camcorder] display described by [block] on the tape, so the look degrades it with the picture.
   *
   * @throws IllegalArgumentException when this look already records a camcorder, or [block] draws it above the
   * overlays.
   */
  public fun camcorder(block: CamcorderBuilder.() -> Unit): TapeLookBuilder =
    apply {
      require(camcorder == null) { "A $format records one camcorder, and this $format already has one." }
      val built = CamcorderBuilder().apply(block).build()
      require(!built.aboveOverlays) {
        "A camcorder recorded on a $format runs ahead of it, so it cannot draw above the overlays. Declare it after " +
          "the $format with aboveOverlays() instead."
      }
      camcorder = built
    }

  /**
   * Starts the look at the strength [from] on the first frame of its scope and eases it to [intensity] over [over],
   * paced by [easing].
   *
   * @throws IllegalArgumentException when [from] is outside `0f..1f`, or [over] is not positive and finite.
   */
  public fun settle(
    from: Float,
    over: Duration,
    easing: Easing = Easing.EaseInOut,
  ): TapeLookBuilder = settle(TapeSettle(from, over, easing))

  /**
   * Sets the tracking to bands that turn up now and then with [chance] in each four second window, shaped by
   * [block].
   */
  public fun events(
    chance: Float = Tracking.DEFAULT_CHANCE,
    block: TrackingBuilder.() -> Unit = {},
  ): TapeLookBuilder {
    val band = TrackingBuilder().apply(block)
    return tracking(Tracking.Events(chance, band.height, band.shift, band.snow))
  }

  /**
   * Sets the tracking to one band rolling top to bottom every [period], at the top of the frame [at] after the first
   * frame of the look's scope and easing off as [settle] says from there, shaped by [block].
   */
  public fun rolling(
    period: Duration = Tracking.DEFAULT_PERIOD,
    at: Duration = Duration.ZERO,
    settle: TrackingSettle? = null,
    block: TrackingBuilder.() -> Unit = {},
  ): TapeLookBuilder {
    val band = TrackingBuilder().apply(block)
    return tracking(Tracking.Rolling(period, band.height, band.shift, band.snow, at, settle))
  }

  internal abstract fun build(): TapeLook
}

internal fun EffectsBuilder.addTapeLook(builder: TapeLookBuilder): EffectsBuilder {
  builder.camcorder?.let { add(it) }
  return add(builder.build())
}
