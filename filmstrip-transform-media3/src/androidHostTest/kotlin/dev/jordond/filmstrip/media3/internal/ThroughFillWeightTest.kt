package dev.jordond.filmstrip.media3.internal

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillEdge
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillMix
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillPass
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class ThroughFillWeightTest {
  private val rate = FrameRate.of(RATE)
  private val magenta = ArgbColor(0xFFFF00FF.toInt())

  @Test
  fun `the weight of a slot is the shared progress at a quarter a half and three quarters`() {
    listOf(Easing.Linear, Easing.EaseInOut).forEach { easing ->
      val pass = ThroughFillPass(listOf(ThroughFillEdge(SLOTS, easing, magenta, colourIsLater = true)), rate, null)

      listOf(SLOTS.first + 2, SLOTS.first + 4, SLOTS.first + 6).forEach { slot ->
        val mix = checkNotNull(pass.mixAt(microsOf(slot))) { "no mix at slot $slot" }

        mix.progress shouldBe transitionProgressAt(slot, SLOTS, easing)
      }
    }
  }

  @Test
  fun `a slot outside every range forwards the frame`() {
    val pass = ThroughFillPass(listOf(ThroughFillEdge(SLOTS, Easing.Linear, magenta, colourIsLater = true)), rate, null)

    pass.mixAt(microsOf(SLOTS.first - 1)).shouldBeNull()
    pass.mixAt(microsOf(SLOTS.last + 1)).shouldBeNull()
  }

  @Test
  fun `the weight reads the edge that holds the slot and keeps its colour and side`() {
    val green = ArgbColor(0xFF308020.toInt())
    val later = 20L..24L
    val pass =
      ThroughFillPass(
        listOf(
          ThroughFillEdge(SLOTS, Easing.Linear, magenta, colourIsLater = true),
          ThroughFillEdge(later, Easing.Linear, green, colourIsLater = false),
        ),
        rate,
        null,
      )

    pass.mixAt(microsOf(SLOTS.first + 3)) shouldBe
      ThroughFillMix(transitionProgressAt(SLOTS.first + 3, SLOTS, Easing.Linear), true, magenta)
    pass.mixAt(microsOf(22)) shouldBe ThroughFillMix(transitionProgressAt(22, later, Easing.Linear), false, green)
  }

  private fun microsOf(slot: Long): Long = outputSlotTime(slot, rate).inWholeMicroseconds

  private companion object {
    const val RATE = 25
    val SLOTS = 10L..19L
  }
}
