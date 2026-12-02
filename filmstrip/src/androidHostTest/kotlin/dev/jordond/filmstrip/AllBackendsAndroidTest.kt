package dev.jordond.filmstrip

import android.content.Context
import dev.jordond.filmstrip.diagnostics.BackendInfo
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertSame

class AllBackendsAndroidTest {
  @Test
  fun `installing a context before building retains its application context`() {
    val application = mockk<Context>()
    val activity = mockk<Context> { every { applicationContext } returns application }

    Filmstrip.installContext(activity)
    Filmstrip { allBackends() }

    assertSame(application, FilmstripContext.get())
  }

  @Test
  fun `all backends with a context registers media3 and the player and then the rest`() {
    val application = mockk<Context>()
    val context = mockk<Context> { every { applicationContext } returns application }

    Filmstrip.installContext(context)
    val components =
      Filmstrip {
        allBackends()
        addBackendInfo(BackendInfo(name = "custom", artifact = "dev.jordond.filmstrip.test:custom"))
      }.components()

    components.backends.map { it.name } shouldBe listOf("media3", "custom")
    components.playerEngineFactories.size shouldBe 1
    components.exportEngineFactories.size shouldBe 1
  }
}
