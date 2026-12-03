package dev.jordond.filmstrip

import android.content.Context
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test

class FilmstripContextTest {
  @Test
  fun `installing keeps the application context rather than the one handed in`() {
    val application = applicationContext()

    FilmstripContext.install(contextOf(application))

    FilmstripContext.get() shouldBeSameInstanceAs application
  }

  @Test
  fun `installing the application context itself keeps that same context`() {
    val application = applicationContext()

    FilmstripContext.install(application)

    FilmstripContext.get() shouldBeSameInstanceAs application
  }

  @Test
  fun `a second install replaces the first`() {
    val first = applicationContext()
    val second = applicationContext()

    FilmstripContext.install(contextOf(first))
    FilmstripContext.get() shouldBeSameInstanceAs first

    FilmstripContext.install(contextOf(second))
    FilmstripContext.get() shouldBeSameInstanceAs second
  }

  @Test
  fun `the startup initializer installs the context it is created with and waits on nothing`() {
    val application = applicationContext()
    val initializer = FilmstripInitializer()

    initializer.create(contextOf(application))

    FilmstripContext.get() shouldBeSameInstanceAs application
    initializer.dependencies().shouldBeEmpty()
  }

  @Test
  fun `installContext retains the application context`() {
    val application = applicationContext()

    Filmstrip.installContext(contextOf(application))

    FilmstripContext.get() shouldBeSameInstanceAs application
  }

  @Test
  fun `the missing context message names installContext`() {
    FilmstripContext.MISSING_CONTEXT shouldContain "Filmstrip.installContext(context)"
  }

  private fun applicationContext(): Context = mockk<Context>().also { every { it.applicationContext } returns it }

  private fun contextOf(application: Context): Context = mockk { every { applicationContext } returns application }
}
