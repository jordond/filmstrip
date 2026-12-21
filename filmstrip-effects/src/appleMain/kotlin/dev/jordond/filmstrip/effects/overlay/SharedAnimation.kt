package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.picture.animated.AnimatedCopies

internal class SharedAnimation(
  val read: AnimatedFlipbookRead,
  val cells: PictureRead<SheetPixels>?,
)

internal typealias SharedAnimations = LoweringShare<Boolean, SharedAnimation>

internal fun ImageOverlay.sharedAnimation(
  animations: SharedAnimations,
  bytes: ByteArray,
  attributes: Attributes,
): SharedAnimation =
  animations.valueFor(image, sheet != null) {
    when (val read = animatedRead(bytes, AnimatedCopies.Apple, sheet = sheet != null)) {
      is AnimatedFlipbookRead.Drawn -> {
        val refusal = flipbookRefusal(attributes, ANIMATED_NO_GRID)
        SharedAnimation(read, if (refusal == null) read.framesAsPixels() else PictureRead.Unsupported(refusal))
      }
      else -> {
        SharedAnimation(read, null)
      }
    }
  }
