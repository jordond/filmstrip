package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.test.compareFrames
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.delay
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidShutterDropMediaTest {
  @Test
  fun aPlayThatDropsFramesShowsNoSharpOne() {
    assumeTwoClipsMix()
    showsNoSharpFrame { source, shutter, stall ->
      Composition(listOf(Track(listOf(Clip(source, effects = listOf(Smear(shutter), stall))))))
    }
  }

  @Test
  fun aPlayThatDropsFramesOfSlowerFootageShowsNoSharpOne() =
    showsNoSharpFrame(SLOWER_RATE) { source, shutter, stall ->
      val opening = Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, LEAD))
      Composition(listOf(Track(listOf(opening, Clip(source, effects = listOf(Smear(shutter), stall))))))
    }

  @Test
  fun aPlayThatDropsFramesInsideADissolveShowsNoSharpOne() {
    assumeTwoClipsMix()
    showsNoSharpFrame { source, shutter, stall ->
      val dissolve = Transition(TransitionKind.Dissolve, DISSOLVE, Easing.Linear)
      Composition(
        listOf(
          Track(
            listOf(
              Clip(source, TimeRange.of(Duration.ZERO, MOVING_LENGTH - LEAD), listOf(Smear(shutter), stall)),
              Clip(
                source,
                TimeRange.of(LEAD, MOVING_LENGTH),
                listOf(Smear(shutter)),
                transitionIn = dissolve,
              ),
            ),
          ),
        ),
      )
    }
  }

  @Test
  fun aPauseOnAFrameThatWaitsRedrawsTheSlotShown() {
    assumeTwoClipsMix()
    val stall = Stall()
    var source: MediaSource? = null

    fun editOf(shutter: Duration?) =
      Composition(listOf(Track(listOf(Clip(checkNotNull(source), effects = listOf(Smear(shutter), stall))))))
    onHeldSurfaceOf(
      Case.Full,
      editOf = { _, effects -> editOf(FULL_SHUTTER).withEffects(effects) },
      sourceOf = { movingClip().also { source = it } },
    ) { rig ->
      val paused = CountDownLatch(1)
      val lost = CountDownLatch(1)
      rig.ready()
      rig.seekAndSettle(OPENS)
      stall.arm(rig.slotTime(STALLED)) {
        lost.countDown()
        paused.await(PAUSES.inWholeMilliseconds, TimeUnit.MILLISECONDS)
      }
      rig.player.play()
      awaitOrFail("a frame to lose its reference") { lost.count == 0L }
      rig.player.pause()
      delay(STALL)
      paused.countDown()
      delay(SETTLES)

      val waited = outputSlotOf(stall.drawn.first { it - rig.slotTime(STALLED) > SHUTTER_REACH }, SLOTS).toInt()
      val slot = rig.reportedSlot()
      val dragged = editOf(FULL_SHUTTER / 4)
      rig.engine.awaitComposition(dragged).shouldBeInstanceOf<SetCompositionResult.Success>()
      delay(SETTLES)
      val picture = rig.view.copyPixels(FIXTURE_FRAME)

      val smeared = (OPENS..waited).associateWith { compareFrames(rig.exportAt(it, dragged), picture).psnrDb }
      val sharp = compareFrames(rig.exportAt(slot, editOf(null)), picture).psnrDb
      val before = compareFrames(rig.exportAt(slot), picture).psnrDb
      withClue("slot $slot shown, $waited waited, matches $smeared, sharp $sharp, undragged $before") {
        slot shouldBeLessThan waited
        smeared.maxBy { it.value }.key shouldBe slot
        smeared.getValue(slot) shouldBeGreaterThan sharp
        smeared.getValue(slot) shouldBeGreaterThan before
      }
    }
    stall.disarm()
  }

  private fun showsNoSharpFrame(
    rate: Int = FIXTURE_FRAME_RATE,
    editOf: (source: MediaSource, shutter: Duration?, stall: Stall) -> Composition,
  ) {
    val stall = Stall()
    var sharp: Composition? = null
    onHeldSurfaceOf(
      Case.Full,
      editOf = { source, effects ->
        sharp = editOf(source, null, stall)
        editOf(source, FULL_SHUTTER, stall).withEffects(effects)
      },
      sourceOf = { movingClip(rate) },
    ) { rig ->
      rig.ready()
      rig.seekAndSettle(OPENS)
      stall.arm(rig.slotTime(STALLED))
      val shown =
        rig.picturesDuring {
          rig.player.play()
          awaitOrFail("the playhead to pass slot $LAST") { rig.player.currentPosition() >= rig.slotTime(LAST) }
          rig.player.pause()
        }
      stall.disarm()

      val drawn = stall.drawn
      withClue("the stall dropped no more than a shutter reaches, the clip drew $drawn") {
        drawn.zipWithNext { before, after -> after - before }.max() shouldBeGreaterThan SHUTTER_REACH
      }
      val slots = OPENS..LAST
      val blurred = slots.map { rig.exportAt(it) }
      val plain = slots.map { rig.exportAt(it, checkNotNull(sharp)) }
      val reads =
        shown.map { picture ->
          val smeared = blurred.map { compareFrames(it, picture).psnrDb }
          val sharpest = plain.maxOf { compareFrames(it, picture).psnrDb }
          Reading(slots.first + smeared.indexOf(smeared.max()), smeared.max(), sharpest)
        }
      withClue("the clip drew $drawn and the surface showed ${reads.joinToString("\n")}") {
        reads.count { it.slot > STALLED } shouldBeGreaterThan 0
        reads.filter { it.slot > STALLED && it.sharp > it.blurred }.shouldBeEmpty()
      }
    }
  }

  private data class Reading(
    val slot: Int,
    val blurred: Double,
    val sharp: Double,
  )

  private companion object {
    const val OPENS = 16
    const val STALLED = 22
    const val LAST = 55
    val DISSOLVE = 1000.milliseconds
    val PAUSES = 5.seconds
    val SETTLES = 2.seconds
    val SLOTS = FrameRate.of(FIXTURE_FRAME_RATE)
  }
}
