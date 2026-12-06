package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.overlay.mergeFrameClock
import dev.jordond.filmstrip.effects.overlay.mergePlaneClock
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MixSide
import dev.jordond.filmstrip.ffmpeg.internal.lowering.transitionMixNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.transitionWeights
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import kotlin.test.Test

internal fun mixTransition(
  slots: LongRange,
  rate: FrameRate,
  easing: Easing = Easing.Linear,
): ResolvedTransition =
  ResolvedTransition(
    kind = TransitionKind.Dissolve,
    window = TimeRange(outputSlotTime(slots.first, rate), outputSlotTime(slots.last + 1, rate)),
    slots = slots,
    easing = easing,
    partner = TransitionPartner.Colour(ArgbColor.Black),
  )

class TransitionMixTest {
  private val rate = FrameRate.of(25)
  private val frame = Size(1920, 1080)

  private fun argument(
    side: MixSide,
    key: String,
    slots: LongRange = 3L..9L,
    easing: Easing = Easing.Linear,
  ): String =
    transitionMixNode(mixTransition(slots, rate, easing), rate, side, frame)
      .arguments
      .single { it.key == key }
      .value

  @Test
  fun `the expression reads the shared plane clock once`() {
    val expression = argument(MixSide.Earlier, "all_expr")

    expression.split(mergePlaneClock(rate)).size shouldBe 2
    expression shouldStartWith "floor(A+(B-A)*(st(0,${mergePlaneClock(rate)});"
  }

  @Test
  fun `the node is enabled on the shared frame clock across the window`() {
    argument(MixSide.Earlier, "enable") shouldBe "between(${mergeFrameClock(rate)},3,9)"
  }

  @Test
  fun `the node never reads the frame counter`() {
    val node = transitionMixNode(mixTransition(3L..40L, rate, Easing.EaseInOut), rate, MixSide.Later, frame)

    node.arguments.forEach { it.value.contains(Regex("\\bN\\b")) shouldBe false }
  }

  @Test
  fun `the frame comes first and the node stops with it`() {
    argument(MixSide.Earlier, "shortest") shouldBe "1"
    argument(MixSide.Earlier, "all_expr") shouldStartWith "floor(A+(B-A)*("
    argument(MixSide.Later, "all_expr") shouldStartWith "floor(B+(A-B)*("
    argument(MixSide.Later, "all_expr") shouldNotContain "floor(A"
  }

  @Test
  fun `a printed weight reads back as the same double`() {
    Easing.entries.forEach { easing ->
      val transition = mixTransition(3L..9L, rate, easing)
      val runs = transitionWeights(transition).runs

      transition.slots.forEach { slot ->
        runs.last { it.from <= slot }.value.toDouble() shouldBe
          transitionProgressAt(slot, transition.slots, easing)
      }
    }
  }

  @Test
  fun `a run starts at each slot whose weight differs from the last`() {
    transitionWeights(mixTransition(3L..9L, rate)).runs.map { it.from } shouldBe (3..9).toList()
  }

  @Test
  fun `a one slot window holds its weight and needs no clock`() {
    val expression = argument(MixSide.Earlier, "all_expr", slots = 4L..4L)

    expression shouldNotContain "st(0"
    expression shouldContain "(1.0000000000000000)"
  }
}
