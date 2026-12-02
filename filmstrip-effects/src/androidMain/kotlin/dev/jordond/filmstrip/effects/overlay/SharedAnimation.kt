package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.picture.animated.AnimatedCopies
import kotlin.time.Duration

internal class SharedAnimation(
  val read: AnimatedFlipbookRead,
  val cells: AnimatedCellsRead?,
)

internal typealias SharedAnimations = LoweringShare<Pair<HdrTransfer?, Boolean>, SharedAnimation>

internal fun ImageOverlay.sharedAnimation(
  animations: SharedAnimations,
  bytes: ByteArray,
  maxSide: Int,
  attributes: Attributes,
): SharedAnimation =
  animations.valueFor(image, attributes.hdrTransfer to (sheet != null)) {
    when (val read = animatedRead(bytes, AnimatedCopies.Media3, sheet = sheet != null)) {
      is AnimatedFlipbookRead.Drawn -> {
        val refusal =
          flipbookRefusal(attributes, ANIMATED_NO_GRID) ?: animatedTextureRefusal(read.picture.shown, maxSide)
        SharedAnimation(
          read,
          if (refusal != null) {
            AnimatedCellsRead.Refused(refusal)
          } else {
            read.cellsFor(attributes.hdrTransfer, Duration.ZERO, checkNotNull(attributes.frameRate))
          },
        )
      }
      else -> {
        SharedAnimation(read, null)
      }
    }
  }
