package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.FrameCollector
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class FrameCollectorTest {
  private var collections = 0
  private val collector = FrameCollector(limitBytes = 100L) { collections++ }

  @Test
  fun `frames under the limit collect nothing`() {
    collector.drew(60L)
    collector.drew(39L)

    collections shouldBe 0
  }

  @Test
  fun `reaching the limit collects once and starts the count again`() {
    collector.drew(60L)
    collector.drew(40L)
    collections shouldBe 1

    collector.drew(99L)
    collections shouldBe 1

    collector.drew(1L)
    collections shouldBe 2
  }

  @Test
  fun `a frame over the limit on its own collects`() {
    collector.drew(250L)

    collections shouldBe 1
  }
}
