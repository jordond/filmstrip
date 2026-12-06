package dev.jordond.filmstrip.media3.internal

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillEdge
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillGeometry
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillMix
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillMode
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillPass
import dev.jordond.filmstrip.media3.internal.transition.geometryIn
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class ThroughFillWeightTest {
  private val rate = FrameRate.of(RATE)
  private val magenta = ArgbColor(0xFFFF00FF.toInt())

  @Test
  fun `the weight of a slot is the shared progress at a quarter a half and three quarters`() {
    listOf(Easing.Linear, Easing.EaseInOut).forEach { easing ->
      val pass =
        ThroughFillPass(
          listOf(ThroughFillEdge(SLOTS, easing, magenta, colourIsLater = true, kind = TransitionKind.Dissolve)),
          rate,
          null,
        )

      listOf(SLOTS.first + 2, SLOTS.first + 4, SLOTS.first + 6).forEach { slot ->
        val mix = checkNotNull(pass.mixAt(microsOf(slot))) { "no mix at slot $slot" }

        mix.progress shouldBe transitionProgressAt(slot, SLOTS, easing)
      }
    }
  }

  @Test
  fun `a slot outside every range forwards the frame`() {
    val pass =
      ThroughFillPass(
        listOf(ThroughFillEdge(SLOTS, Easing.Linear, magenta, colourIsLater = true, kind = TransitionKind.Dissolve)),
        rate,
        null,
      )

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
          ThroughFillEdge(SLOTS, Easing.Linear, magenta, colourIsLater = true, kind = TransitionKind.Dissolve),
          ThroughFillEdge(later, Easing.Linear, green, colourIsLater = false, kind = TransitionKind.Dissolve),
        ),
        rate,
        null,
      )

    pass.mixAt(microsOf(SLOTS.first + 3)) shouldBe
      ThroughFillMix(
        transitionProgressAt(SLOTS.first + 3, SLOTS, Easing.Linear),
        true,
        magenta,
        TransitionKind.Dissolve,
      )
    pass.mixAt(microsOf(22)) shouldBe
      ThroughFillMix(transitionProgressAt(22, later, Easing.Linear), false, green, TransitionKind.Dissolve)
  }

  @Test
  fun `a wipe edge at a third and two thirds is the shared edge on its own axis`() {
    TransitionEdge.entries.forEach { from ->
      listOf(SLOTS.first + 2, SLOTS.first + 6).forEach { slot ->
        val geometry = geometryAt(TransitionKind.Wipe(from), slot, WIDTH, HEIGHT)
        val extent = if (from.isVertical()) HEIGHT else WIDTH
        val progress = transitionProgressAt(slot, SLOTS, Easing.Linear)

        geometry shouldBe
          ThroughFillGeometry(
            ThroughFillMode.Wipe,
            from.isVertical(),
            from == TransitionEdge.End || from == TransitionEdge.Bottom,
            extent,
            wipeEdgePx(progress, extent),
          )
      }
    }
  }

  @Test
  fun `a slide and a push offset at a third and two thirds is the shared offset`() {
    TransitionEdge.entries.forEach { from ->
      listOf(SLOTS.first + 2, SLOTS.first + 6).forEach { slot ->
        val extent = if (from.isVertical()) HEIGHT else WIDTH
        val progress = transitionProgressAt(slot, SLOTS, Easing.Linear)

        geometryAt(TransitionKind.Slide(from), slot, WIDTH, HEIGHT).let {
          it.mode shouldBe ThroughFillMode.Slide
          it.edgePx shouldBe slideOffsetPx(progress, extent)
        }
        geometryAt(TransitionKind.Push(from), slot, WIDTH, HEIGHT).let {
          it.mode shouldBe ThroughFillMode.Push
          it.edgePx shouldBe slideOffsetPx(progress, extent)
        }
      }
    }
  }

  @Test
  fun `a dissolve and a slot outside the window draw the plain mix`() {
    val pass =
      ThroughFillPass(listOf(ThroughFillEdge(SLOTS, Easing.Linear, magenta, true, TransitionKind.Dissolve)), rate, null)

    pass.mixAt(microsOf(SLOTS.first + 3)).geometryIn(WIDTH, HEIGHT).mode shouldBe ThroughFillMode.Mix
    pass.mixAt(microsOf(SLOTS.last + 1)).geometryIn(WIDTH, HEIGHT).mode shouldBe ThroughFillMode.Mix
  }

  private fun TransitionEdge.isVertical() = this == TransitionEdge.Top || this == TransitionEdge.Bottom

  private fun geometryAt(
    kind: TransitionKind,
    slot: Long,
    width: Int,
    height: Int,
  ): ThroughFillGeometry {
    val pass = ThroughFillPass(listOf(ThroughFillEdge(SLOTS, Easing.Linear, magenta, true, kind)), rate, null)
    return pass.mixAt(microsOf(slot)).geometryIn(width, height)
  }

  private fun microsOf(slot: Long): Long = outputSlotTime(slot, rate).inWholeMicroseconds

  private companion object {
    const val RATE = 25
    const val WIDTH = 34
    const val HEIGHT = 18
    val SLOTS = 10L..19L
  }
}
