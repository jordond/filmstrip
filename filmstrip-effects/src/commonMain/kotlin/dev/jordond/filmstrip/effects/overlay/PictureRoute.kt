package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.YcbcrEvaluator
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.picture.heif.RestatedHeif
import dev.jordond.filmstrip.picture.heif.UnturnedHeif

internal sealed interface PictureRoute {
  class Decoded(
    val bytes: ByteArray,
    val limits: List<Degradation> = emptyList(),
  ) : PictureRoute

  class Evaluated(
    val bytes: ByteArray,
    val evaluator: YcbcrEvaluator,
    val bitDepth: Int,
  ) : PictureRoute

  class Refused(
    val message: String,
  ) : PictureRoute
}

internal inline fun routed(
  rewrite: RestatedHeif,
  notRestated: PictureRoute.Refused,
  landed: (ByteArray) -> PictureRoute,
): PictureRoute =
  when (rewrite) {
    is UnturnedHeif.Refused -> rewrite.refusal()
    is RestatedHeif.Unrestated -> notRestated
    is RestatedHeif.Restated -> landed(rewrite.bytes)
  }

internal fun UnturnedHeif.Refused.refusal(): PictureRoute.Refused = PictureRoute.Refused(message)
