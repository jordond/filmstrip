package dev.jordond.filmstrip.effects.filters.vhs

import dev.jordond.filmstrip.edit.EffectsBuilder
import dev.jordond.filmstrip.edit.FilmstripDsl
import dev.jordond.filmstrip.effects.filters.tape.TapeLookBuilder
import dev.jordond.filmstrip.effects.filters.tape.addTapeLook

/**
 * Adds a [Vhs] look described by [block].
 *
 * ```
 * vhs {
 *   intensity(0.6f)
 *   tape(TapeSpeed.SP)
 *   rolling(period = 6.seconds, at = 2.seconds) { snow(0.8f) }
 *   settle(from = 1f, over = 3.seconds)
 *   camcorder { rec() }
 * }
 * ```
 *
 * A [TapeLookBuilder.camcorder] inside [block] is added ahead of the [Vhs], so its display is recorded on the tape.
 */
public fun EffectsBuilder.vhs(block: VhsBuilder.() -> Unit = {}): EffectsBuilder =
  addTapeLook(VhsBuilder().apply(block))

/**
 * Describes a [Vhs]. Every value starts at the one [Vhs] uses unless it is given one.
 */
@FilmstripDsl
public class VhsBuilder internal constructor() : TapeLookBuilder("vhs") {
  private var tape: TapeSpeed = TapeSpeed.EP
  private var snow: Float = 0f

  /**
   * Sets the tape speed, which sets how soft the picture is.
   */
  public fun tape(tape: TapeSpeed): VhsBuilder = apply { this.tape = tape }

  /**
   * Sets how far the whole frame mixes toward snow at full strength, from `0f` which keeps the picture to `1f`.
   */
  public fun snow(snow: Float): VhsBuilder = apply { this.snow = snow }

  override fun build(): Vhs = Vhs(intensity, tape, seed, tracking, clock, settle, snow, motionBlur)
}

/**
 * Shapes a [Tracking] band for [TapeLookBuilder.events] or [TapeLookBuilder.rolling].
 */
@FilmstripDsl
public class TrackingBuilder internal constructor() {
  internal var height: Float = Tracking.DEFAULT_HEIGHT
  internal var shift: Float = Tracking.DEFAULT_SHIFT
  internal var snow: Float = Tracking.DEFAULT_SNOW

  /**
   * Sets how tall the band is, as a fraction of the frame height from `0.02f` to `0.5f`.
   */
  public fun height(height: Float): TrackingBuilder = apply { this.height = height }

  /**
   * Sets the largest sideways slide inside the band, as a fraction of the frame width from `0f` to `0.1f`.
   */
  public fun shift(shift: Float): TrackingBuilder = apply { this.shift = shift }

  /**
   * Sets how far the middle of the band mixes toward snow, from `0f` which keeps the picture to `1f`.
   */
  public fun snow(snow: Float): TrackingBuilder = apply { this.snow = snow }
}
