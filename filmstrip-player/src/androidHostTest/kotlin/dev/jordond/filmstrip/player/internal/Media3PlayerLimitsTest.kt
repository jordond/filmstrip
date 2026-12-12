package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

class Media3PlayerLimitsTest {
  @Test
  fun `a surface that changed before a graph is up is handed back, playing or not`() {
    for (playing in listOf(false, true)) {
      surfaceChangeAction(hasGraph = false, SurfaceChange.Shape, playing) shouldBe SurfaceResize.Reapply
      surfaceChangeAction(hasGraph = false, SurfaceChange.Handed, playing) shouldBe SurfaceResize.Reapply
    }
  }

  @Test
  fun `a buffer that changed shape under a graph is redrawn, playing or not`() {
    surfaceChangeAction(hasGraph = true, SurfaceChange.Shape, playing = false) shouldBe SurfaceResize.Redraw
    surfaceChangeAction(hasGraph = true, SurfaceChange.Shape, playing = true) shouldBe SurfaceResize.Redraw
  }

  @Test
  fun `an output handed to a player that is not playing is seeked back to the held slot`() {
    surfaceChangeAction(hasGraph = true, SurfaceChange.Handed, playing = false) shouldBe SurfaceResize.Represent
  }

  @Test
  fun `an output handed to a playing player is only redrawn`() {
    surfaceChangeAction(hasGraph = true, SurfaceChange.Handed, playing = true) shouldBe SurfaceResize.Redraw
  }

  @Test
  fun `a surface lost under a player that is not playing is seeked back so the held slot waits for the next`() {
    surfaceChangeAction(hasGraph = true, SurfaceChange.Lost, playing = false) shouldBe SurfaceResize.Represent
  }

  @Test
  fun `a surface lost while playing or before a graph is up is left alone`() {
    surfaceChangeAction(hasGraph = true, SurfaceChange.Lost, playing = true) shouldBe SurfaceResize.Leave
    surfaceChangeAction(hasGraph = false, SurfaceChange.Lost, playing = false) shouldBe SurfaceResize.Leave
    surfaceChangeAction(hasGraph = false, SurfaceChange.Lost, playing = true) shouldBe SurfaceResize.Leave
  }

  @Test
  fun `a surface attached where one was drawn onto is seeked back only under a paused graph`() {
    attachSeeksBack(drawnBefore = true, hasGraph = true, playing = false) shouldBe true
    attachSeeksBack(drawnBefore = true, hasGraph = true, playing = true) shouldBe false
    attachSeeksBack(drawnBefore = true, hasGraph = false, playing = false) shouldBe false
    attachSeeksBack(drawnBefore = false, hasGraph = true, playing = false) shouldBe false
  }

  @Test
  fun `the nudge is two milliseconds before, or two after near zero`() {
    seekNudgeMs(0) shouldBe 2
    seekNudgeMs(1) shouldBe 3
    seekNudgeMs(2) shouldBe 0
    seekNudgeMs(4_171) shouldBe 4_169
  }

  @Test
  fun `a nudge drifting under a millisecond never shares a millisecond with its target`() {
    listOf(0L, 1L, 2L, 33L, 4_171L).forEach { targetMs ->
      val nudgeUs = seekNudgeMs(targetMs) * 1_000
      val targetUs = targetMs * 1_000
      listOf(-999L, -1L, 0L, 1L, 999L).forEach { nudgeDrift ->
        listOf(-999L, 0L, 999L).forEach { targetDrift ->
          val nudged = (nudgeUs + nudgeDrift).coerceAtLeast(0) / 1_000
          val landed = if (targetMs == 0L) 0 else (targetUs + targetDrift) / 1_000
          nudged shouldNotBe landed
          nudged shouldNotBe targetMs
        }
      }
    }
  }

  @Test
  fun `the seek to a key reaches it and the nudge beside it does not, at any speed`() {
    for (speed in listOf(1.0 / 32, 0.25, 0.5, 0.7, 1.0, 2.0, 3.3, 32.0)) {
      val sourceAt = { time: Duration -> time * speed }
      val span = { from: Duration, to: Duration -> sourceAt(to) - sourceAt(from) }
      for (positionMs in listOf(2L, 33L, 1_933L, 86_400_000L)) {
        for (inside in listOf(1L, 332L, 500L, 999L)) {
          val mediaAt = positionMs.milliseconds
          val key = mediaAt + inside.microseconds
          val reach = keySeekReach(mediaAt, key, span).shouldNotBeNull()

          sourceAt(mediaAt) + reach shouldBeGreaterThanOrEqualTo sourceAt(key)
          sourceAt(seekNudgeMs(positionMs).milliseconds) + reach shouldBeLessThan sourceAt(key)
        }
      }
    }
  }

  @Test
  fun `the reach crosses a speed change by the source it plays either side`() {
    val change = 1_933.milliseconds
    val sourceAt = { time: Duration -> if (time < change) time * 0.5 else change * 0.5 + (time - change) * 4.0 }
    val span = { from: Duration, to: Duration -> sourceAt(to) - sourceAt(from) }
    val key = change + 332.microseconds
    val reach = keySeekReach(change, key, span).shouldNotBeNull()

    reach shouldBe KEY_REACH_SLACK * 0.5 + 332.microseconds * 4.0
    sourceAt(seekNudgeMs(change.inWholeMilliseconds).milliseconds) + reach shouldBeLessThan sourceAt(key)
  }

  @Test
  fun `a key on the millisecond itself needs no reach`() {
    keySeekReach(33.milliseconds, 33.milliseconds) { from, to -> to - from } shouldBe null
  }

  @Test
  fun `a paused seek outside a scrub goes through the nudge unless the player reports resting on its target`() {
    seekGoesThroughNudge(fresh = false, skipped = false, playing = false, scrubbing = false, resting = false) shouldBe
      true
    seekGoesThroughNudge(fresh = false, skipped = true, playing = false, scrubbing = false, resting = true) shouldBe
      false
  }

  @Test
  fun `a playing seek is handed over as it is`() {
    seekGoesThroughNudge(fresh = false, skipped = false, playing = true, scrubbing = false, resting = true) shouldBe
      false
    seekGoesThroughNudge(fresh = false, skipped = false, playing = true, scrubbing = true, resting = true) shouldBe
      false
  }

  @Test
  fun `a scrub is handed over as it is unless it is onto the millisecond the player rests on`() {
    seekGoesThroughNudge(fresh = false, skipped = false, playing = false, scrubbing = true, resting = false) shouldBe
      false
    seekGoesThroughNudge(fresh = false, skipped = false, playing = false, scrubbing = true, resting = true) shouldBe
      true
  }

  @Test
  fun `a seek that has to be carried out always goes through the nudge`() {
    for (skipped in listOf(false, true)) {
      for (playing in listOf(false, true)) {
        for (scrubbing in listOf(false, true)) {
          for (resting in listOf(false, true)) {
            seekGoesThroughNudge(fresh = true, skipped, playing, scrubbing, resting) shouldBe true
          }
        }
      }
    }
  }

  @Test
  fun `the nudge is never the position itself and never before zero`() {
    for (positionMs in listOf(0L, 1L, 2L, 33L, 1_000L, 86_400_000L)) {
      val nudge = seekNudgeMs(positionMs)
      nudge shouldNotBe positionMs
      nudge shouldBeGreaterThanOrEqual 0
    }
  }

  @Test
  fun `the buffer is fixed to a rendered frame that changed, and left alone otherwise`() {
    previewBufferChange(current = null, rendered = Size(1920, 1080)) shouldBe Size(1920, 1080)
    previewBufferChange(current = Size(1920, 1080), rendered = Size(1080, 1920)) shouldBe Size(1080, 1920)
    previewBufferChange(current = Size(1920, 1080), rendered = Size(1920, 1080)) shouldBe null
    previewBufferChange(current = Size(1920, 1080), rendered = Size(0, 0)) shouldBe null
  }

  @Test
  fun `an equal edit costs the platform nothing at all`() {
    loadCostFor(CompositionDiff.Equal, hasGraph = true) { false } shouldBe LoadCost.Nothing
  }

  @Test
  fun `a parameter change the standing graph took costs a redraw, and one it refused costs a rebuild`() {
    loadCostFor(CompositionDiff.ParametersOnly, hasGraph = true) { true } shouldBe LoadCost.Parameters
    loadCostFor(CompositionDiff.ParametersOnly, hasGraph = true) { false } shouldBe LoadCost.Rebuild
  }

  @Test
  fun `a structural change is never offered to the standing graph`() {
    var offered = false
    loadCostFor(CompositionDiff.Structural, hasGraph = true) {
      offered = true
      true
    } shouldBe LoadCost.Rebuild
    offered shouldBe false
  }

  @Test
  fun `the first edit rebuilds whatever the diff says, there being no graph to reuse`() {
    loadCostFor(CompositionDiff.Equal, hasGraph = false) { true } shouldBe LoadCost.Rebuild
    loadCostFor(CompositionDiff.ParametersOnly, hasGraph = false) { true } shouldBe LoadCost.Rebuild
  }
}
