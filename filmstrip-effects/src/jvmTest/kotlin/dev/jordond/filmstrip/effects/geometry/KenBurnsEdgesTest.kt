package dev.jordond.filmstrip.effects.geometry

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.geometry.NormalizedRect
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class KenBurnsEdgesTest {
  private val pan = KenBurns(NormalizedRect(0.1f, 0.2f, 0.9f, 0.8f), NormalizedRect(0.3f, 0.4f, 0.7f, 0.6f))
  private val span = TimeRange.of(1500.milliseconds, 4.seconds)

  @Test
  fun `a pan writes four edges that each read the clock over the span`() {
    val edges = kenBurnsEdges(pan, span, clock = "t")

    edges shouldHaveSize 4
    edges.forEach { it shouldContain "clip((t-1.5)/2.5,0,1)" }
  }

  @Test
  fun `an eased fraction handed in replaces the clock read`() {
    val edges = edgesOf(pan, "ld(0)")

    edges.forEach {
      it shouldContain "*ld(0))"
      it shouldNotContain "clip"
    }
  }

  @Test
  fun `each edge starts at the pan's own edge as a plain number`() {
    val edges = edgesOf(pan, "ld(0)")

    edges.map {
      it
        .removePrefix("(")
        .substringBefore("+")
        .toDouble()
        .toFloat()
    } shouldBe
      listOf(pan.from.left, pan.from.top, pan.from.right, pan.from.bottom)
  }
}
