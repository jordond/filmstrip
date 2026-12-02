package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.Effect

internal fun interface EffectWrapper {
  fun wrap(effect: Effect): Effect
}

internal val UnwrappedEffects: EffectWrapper = EffectWrapper { it }
