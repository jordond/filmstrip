package dev.jordond.filmstrip.transform.internal.geometry

import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.Flip
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size

internal class OpaqueTracker(
  private val sourceHasAlpha: Boolean = false,
) {
  private var open: NormalizedRect? = null
  private var barred = false

  fun before(spec: EffectSpec): NormalizedRect? =
    when {
      sourceHasAlpha || barred -> null
      spec.readsCanvas() -> open ?: NormalizedRect.Full
      else -> NormalizedRect.Full
    }

  fun advance(
    spec: EffectSpec,
    size: Size,
    next: Size,
  ) {
    val pending = open
    when {
      spec.makesCanvas() -> {
        val placed = placeIn(size, next, (spec as Crop).fit)
        open = pending?.placedIn(placed) ?: placed
      }
      pending == null -> {}
      spec.readsCanvas() -> {
        if (!pending.covers(size)) barred = true
        open = null
      }
      spec is Flip -> {
        open = pending.flipped(spec.axis)
      }
    }
  }
}
