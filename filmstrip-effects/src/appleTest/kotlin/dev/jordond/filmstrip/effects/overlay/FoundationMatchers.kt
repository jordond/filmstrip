package dev.jordond.filmstrip.effects.overlay

import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue

inline fun <reified T : Any> Any?.shouldBeObjC(): T {
  withClue("$this is not a ${T::class.simpleName}") { (this is T).shouldBeTrue() }
  return this as T
}
