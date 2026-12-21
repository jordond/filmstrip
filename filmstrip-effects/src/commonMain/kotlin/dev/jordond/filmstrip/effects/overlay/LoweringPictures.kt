package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.media.ImageSource
import kotlin.concurrent.Volatile

internal class LoweringPictures<T : Any>(
  private val read: (ImageSource) -> T,
) {
  @Volatile
  private var held: Map<ImageSource, T> = emptyMap()

  fun readFor(composition: Composition) {
    held =
      overlayEffectsOf(composition)
        .filterIsInstance<ImageOverlay>()
        .map { it.image }
        .filterNot { it is ImageSource.Bytes }
        .distinct()
        .associateWith(read)
  }

  operator fun get(source: ImageSource): T = held[source] ?: read(source)
}

internal class HeldBytes(
  val bytes: ByteArray?,
  val refusal: String? = null,
)

internal fun overlayEffectsOf(composition: Composition): List<EffectSpec> =
  composition.effects +
    composition.tracks.flatMap { track -> track.effects + track.clips.flatMap { it.effects } }
