package dev.jordond.filmstrip.media3.internal

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.random.Random
import kotlin.test.Test

class LatestTimesTest {
  @Test
  fun `the two latest times are kept whatever order they were written in`() {
    val random = Random(7)
    val runs =
      listOf(
        emptyList(),
        listOf(-40L),
        listOf(80L, 80L),
        listOf(0L, 120L, 40L, 80L, 240L, 160L, 200L),
        listOf(-60L, -20L, -40L),
      ) + List(200) { List(random.nextInt(1, 12)) { random.nextLong(-5, 6) } }

    runs.forEach { times ->
      val latest = LatestTimes().also { times.forEach(it::add) }.toList()

      withClue("of $times") {
        latest shouldBe times.sortedDescending().take(2)
        copiedAudioEndOf(latest, UNIT) shouldBe copiedAudioEndOf(times, UNIT)
        copiedVideoEndOf(latest, GRID_END) shouldBe copiedVideoEndOf(times, GRID_END)
        media3WebmTrackEndOf(latest) shouldBe media3WebmTrackEndOf(times)
      }
    }
  }
}

private const val UNIT = 21L
private const val GRID_END = 4L
