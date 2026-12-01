package dev.jordond.filmstrip

import io.kotest.matchers.shouldBe
import java.lang.reflect.Modifier
import kotlin.test.Test

class CompiledVersionTest {
  @Test
  fun `the compiled version is a constant equal to the running version`() {
    val field = FilmstripBuild::class.java.getDeclaredField("COMPILED_VERSION")

    listOf(Modifier.isPublic(field.modifiers), Modifier.isStatic(field.modifiers), Modifier.isFinal(field.modifiers))
      .shouldBe(listOf(true, true, true))
    field.get(null) shouldBe FilmstripVersion.name
  }
}
