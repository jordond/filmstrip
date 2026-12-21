package dev.jordond.filmstrip.effects.color

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.edit.EffectsBuilder
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage

/**
 * Tone the frame towards the warm brown of an old photograph.
 *
 * The tone is the one `filter: sepia()` in a browser applies, blended with the untouched frame by
 * [intensity].
 *
 * @property intensity How much of the tone to apply, where `0f` leaves the frame unchanged and `1f`
 * is fully toned. Values outside that range are clamped to it.
 * @throws IllegalArgumentException when [intensity] is not a finite number.
 */
@Immutable
@Poko
public class Sepia(
  public val intensity: Float = 1f,
) : EffectSpec {
  init {
    require(intensity.isFinite()) { "A sepia intensity has to be a finite number, not $intensity." }
  }

  override val id: EffectId get() = EffectIds.SEPIA

  override val stage: EffectStage get() = EffectStage.Color
}

/**
 * Tone the frame sepia by [intensity], where `1f` is fully toned.
 */
public fun EffectsBuilder.sepia(intensity: Float = 1f): EffectsBuilder = add(Sepia(intensity))

internal val Sepia.mix: Float get() = intensity.coerceIn(0f, 1f)

internal val Sepia.matrix: ColorMatrix
  get() {
    val keep = 1f - mix
    return ColorMatrix(
      rr = keep + mix * 0.393f,
      rg = mix * 0.769f,
      rb = mix * 0.189f,
      gr = mix * 0.349f,
      gg = keep + mix * 0.686f,
      gb = mix * 0.168f,
      br = mix * 0.272f,
      bg = mix * 0.534f,
      bb = keep + mix * 0.131f,
    )
  }
