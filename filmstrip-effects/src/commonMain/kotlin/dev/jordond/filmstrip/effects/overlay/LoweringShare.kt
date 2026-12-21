package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.ImageSource
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

@OptIn(ExperimentalAtomicApi::class)
internal class LoweringShare<K, V : Any> {
  private val state = AtomicReference(Shared<K, V>(emptySet(), emptyMap()))

  fun readFor(composition: Composition) {
    val sources = overlayEffectsOf(composition).filterIsInstance<ImageOverlay>().map { it.image }.toSet()
    state.store(Shared(sources, emptyMap()))
  }

  fun valueFor(
    source: ImageSource,
    key: K,
    build: () -> V,
  ): V {
    val at = source to key
    while (true) {
      val current = state.load()
      if (source !in current.named) return build()
      current.built[at]?.let { return it.value }
      val made = lazy(LazyThreadSafetyMode.SYNCHRONIZED, build)
      if (state.compareAndSet(current, Shared(current.named, current.built + (at to made)))) return made.value
    }
  }

  private class Shared<K, V : Any>(
    val named: Set<ImageSource>,
    val built: Map<Pair<ImageSource, K>, Lazy<V>>,
  )
}
