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
import dev.jordond.filmstrip.media3.internal.preview.MEDIA3_DROPS_IN_A_ROW
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.test.compareFrames
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidShutterDropMediaTest {
  @Test
  fun aPlayThatDropsFramesShowsNoSharpOne() {
    assumeTwoClipsMix()
    val drawn = DrawnClip()
    showsNoSharpFrame(listOf(drawn)) { source, shutter ->
      Composition(listOf(Track(listOf(Clip(source, effects = listOf(Smear(shutter), drawn.stall))))))
    }
  }

  @Test
  fun aPlayThatDropsFramesOfSlowerFootageShowsNoSharpOne() {
    val drawn = DrawnClip(startsAt = LEAD, rate = SLOWER_RATE)
    showsNoSharpFrame(listOf(drawn), SLOWER_RATE) { source, shutter ->
      val opening = Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, LEAD))
      Composition(listOf(Track(listOf(opening, Clip(source, effects = listOf(Smear(shutter), drawn.stall))))))
    }
  }

  @Test
  fun aPlayThatDropsFramesInsideADissolveShowsNoSharpOne() {
    assumeTwoClipsMix()
    val leaving = DrawnClip(length = MOVING_LENGTH - LEAD)
    val coming = DrawnClip(startsAt = MOVING_LENGTH - LEAD - DISSOLVE, length = MOVING_LENGTH - LEAD, blocks = false)
    showsNoSharpFrame(listOf(leaving, coming)) { source, shutter ->
      val dissolve = Transition(TransitionKind.Dissolve, DISSOLVE, Easing.Linear)
      Composition(
        listOf(
          Track(
            listOf(
              Clip(source, TimeRange.of(Duration.ZERO, leaving.length), listOf(Smear(shutter), leaving.stall)),
              Clip(
                source,
                TimeRange.of(LEAD, MOVING_LENGTH),
                listOf(Smear(shutter), coming.stall),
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
    val drawn = DrawnClip()
    var source: MediaSource? = null

    fun editOf(shutter: Duration?) =
      Composition(listOf(Track(listOf(Clip(checkNotNull(source), effects = listOf(Smear(shutter), drawn.stall))))))
    onHeldSurfaceOf(
      Case.Full,
      editOf = { _, effects -> editOf(FULL_SHUTTER).withEffects(effects) },
      sourceOf = { movingClip().also { source = it } },
    ) { rig ->
      val paused = CountDownLatch(1)
      val lost = CompletableDeferred<Duration>()
      rig.ready()
      rig.seekAndSettle(OPENS)
      drawn.stall.arm(rig.slotTime(STALLS)) { at ->
        lost.complete(at)
        paused.await(PAUSES.inWholeMilliseconds, TimeUnit.MILLISECONDS)
      }
      rig.player.play()
      awaitOrFail("a frame to lose its reference") { lost.isCompleted }
      rig.player.pause()
      delay(STALL)
      paused.countDown()
      delay(SETTLES)
      drawn.stall.disarm()

      val judged = drawn.judged(rig.slotTime(OPENS))
      val waited = slotOf(lost.await())
      val before = judged.takeWhile { it.at < lost.await() }.lastOrNull { it.judged == Judged.Blurred }
      val expected = before?.let { slotOf(it.at) } ?: OPENS
      val slot = rig.reportedSlot()
      val dragged = editOf(FULL_SHUTTER / 4)
      rig.engine.awaitComposition(dragged).shouldBeInstanceOf<SetCompositionResult.Success>()
      delay(SETTLES)
      val picture = rig.view.copyPixels(FIXTURE_FRAME)

      val near = (expected - AROUND..waited + AROUND) + (slot - AROUND..slot + AROUND)
      val slots = near.distinct().filter { it in 0..<slotOf(MOVING_LENGTH) }
      val smeared = slots.associateWith { compareFrames(rig.exportAt(it, dragged), picture).psnrDb }
      val sharp = compareFrames(rig.exportAt(expected, editOf(null)), picture).psnrDb
      val undragged = compareFrames(rig.exportAt(expected), picture).psnrDb
      withClue(
        "slot $slot shown, $expected expected, $waited waited, matches $smeared, sharp $sharp, undragged $undragged, " +
          "the clip drew $judged",
      ) {
        judged.first { it.at == lost.await() }.judged shouldBe Judged.Held
        slot shouldBe expected
        smeared.maxBy { it.value }.key shouldBe expected
        smeared.getValue(expected) shouldBeGreaterThan sharp
        smeared.getValue(expected) shouldBeGreaterThan undragged
      }
    }
  }

  private fun showsNoSharpFrame(
    clips: List<DrawnClip>,
    rate: Int = FIXTURE_FRAME_RATE,
    editOf: (source: MediaSource, shutter: Duration?) -> Composition,
  ) {
    var sharp: Composition? = null
    onHeldSurfaceOf(
      Case.Full,
      editOf = { source, effects ->
        sharp = editOf(source, null)
        editOf(source, FULL_SHUTTER).withEffects(effects)
      },
      sourceOf = { movingClip(rate) },
    ) { rig ->
      val opened = rig.slotTime(OPENS)

      fun judged() = clips.map { it.judged(opened) }

      rig.ready()
      rig.seekAndSettle(OPENS)
      clips.forEach { it.stall.arm(rig.slotTime(STALLS)) }
      val shown =
        rig.picturesDuring {
          rig.player.play()
          awaitOrFail("the play to lose a frame and blur a later one, or to end") {
            rig.player.state.value.status == PlaybackStatus.Ended || judged().any(::recovers)
          }
          delay(SETTLE)
          rig.player.pause()
        }
      clips.forEach { it.stall.disarm() }

      val drawn = judged()
      withClue("the play lost no frame, the clips drew $drawn") {
        drawn.any(if (twoClipsLimit() == null) ::losesOneBeforeAnother else ::dropsTheMost) shouldBe true
      }
      val let = drawn.flatten().filter { it.judged == Judged.LetThrough }.map { slotOf(it.at) }
      val held = drawn.flatten().filter { it.judged == Judged.Held }.map { slotOf(it.at) }
      val opening = OPENS..maxOf(OPENS, slotOf(clips.minOf { it.startsAt }) - 1)
      val slots = (opening + drawn.flatten().map { slotOf(it.at) }).distinct()
      val blurred = slots.map { rig.exportAt(it) }
      val plain = slots.map { rig.exportAt(it, checkNotNull(sharp)) }
      val reads =
        shown.map { picture ->
          val smeared = blurred.map { compareFrames(it, picture).psnrDb }
          val sharpest = plain.map { compareFrames(it, picture).psnrDb }
          Reading(
            slot = slots[smeared.indexOf(smeared.max())],
            blurred = smeared.max(),
            sharpSlot = slots[sharpest.indexOf(sharpest.max())],
            sharp = sharpest.max(),
          )
        }
      withClue("the clips drew $drawn and the surface showed ${reads.joinToString("\n")}") {
        reads.count { it.slot > STALLS } shouldBeGreaterThan 0
        reads.filter { maxOf(it.blurred, it.sharp) < MIN_PSNR_DB }.shouldBeEmpty()
        reads
          .filter { it.sharp > it.blurred }
          .filterNot { it.sharpSlot in let && it.sharpSlot !in held }
          .shouldBeEmpty()
      }
    }
  }

  private fun slotOf(time: Duration): Int = outputSlotOf(time, SLOTS).toInt()

  private fun recovers(drawn: List<DrawnFrame>): Boolean =
    drawn.dropWhile { it.judged == Judged.Blurred }.any { it.judged == Judged.Blurred }

  private fun losesOneBeforeAnother(drawn: List<DrawnFrame>): Boolean =
    drawn.dropLast(1).any { it.judged != Judged.Blurred }

  private fun dropsTheMost(drawn: List<DrawnFrame>): Boolean =
    drawn.zipWithNext { before, after -> after.index - before.index }.any { it > MEDIA3_DROPS_IN_A_ROW }

  private class DrawnClip(
    val startsAt: Duration = Duration.ZERO,
    val length: Duration = MOVING_LENGTH,
    rate: Int = FIXTURE_FRAME_RATE,
    blocks: Boolean = true,
  ) {
    val stall = Stall(blocks)

    private val frameTime = 1.seconds / rate

    fun judged(opened: Duration): List<DrawnFrame> {
      val standing = (opened - startsAt).takeIf { it >= Duration.ZERO }
      return lostFrames(stall.drawn.map { it - startsAt }, frameTime, (length / frameTime).roundToInt(), standing)
        .map { it.copy(at = it.at + startsAt) }
    }
  }

  private data class Reading(
    val slot: Int,
    val blurred: Double,
    val sharpSlot: Int,
    val sharp: Double,
  )

  private companion object {
    const val OPENS = 4
    const val STALLS = 8
    const val AROUND = 2
    val DISSOLVE = 1000.milliseconds
    val PAUSES = 5.seconds
    val SETTLES = 2.seconds
    val SLOTS = FrameRate.of(FIXTURE_FRAME_RATE)
  }
}
