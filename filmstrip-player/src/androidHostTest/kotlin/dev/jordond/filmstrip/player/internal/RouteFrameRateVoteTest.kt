package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class RouteFrameRateVoteTest {
  @Test
  fun `a playing route asks the display for the output frame rate`() {
    routeSurfaceFrameRateOf(FrameRate.of(30_000, 1_001), playing = true) shouldBe
      FrameRate.of(30_000, 1_001).toDouble().toFloat()
  }

  @Test
  fun `a route that is not playing or has no plan asks for nothing`() {
    routeSurfaceFrameRateOf(FrameRate.of(30), playing = false) shouldBe 0f
    routeSurfaceFrameRateOf(null, playing = true) shouldBe 0f
  }

  @Test
  fun `the vote follows play and pause and is sent once per change`() {
    val rig = VoteRig()
    rig.vote.load(FrameRate.of(24))

    rig.vote.playing(true)
    rig.vote.playing(true)
    rig.vote.playing(false)

    rig.sent shouldBe listOf("a" to 0f, "a" to 24f, "a" to 0f)
  }

  @Test
  fun `a new surface is voted again even when the rate stays the same`() {
    val rig = VoteRig()
    rig.vote.load(FrameRate.of(30))
    rig.vote.playing(true)

    rig.surface = "b"
    rig.vote.renew()

    rig.sent shouldBe listOf("a" to 0f, "a" to 30f, "b" to 30f)
  }

  @Test
  fun `with no surface nothing is voted and the next surface gets the standing rate`() {
    val rig = VoteRig(surface = null)
    rig.vote.load(FrameRate.of(60))
    rig.vote.playing(true)

    rig.sent.shouldBeEmpty()

    rig.surface = "a"
    rig.vote.renew()

    rig.sent shouldBe listOf("a" to 60f)
  }

  private class VoteRig(
    var surface: String? = "a",
  ) {
    val sent = mutableListOf<Pair<String, Float>>()

    val vote = RouteFrameRateVote({ surface }) { target, rate -> sent += target to rate }
  }
}
