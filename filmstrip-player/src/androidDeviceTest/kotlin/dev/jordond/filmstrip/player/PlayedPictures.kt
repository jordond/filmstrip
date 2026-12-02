package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.internal.HandedFrames
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.microseconds

/**
 * What the surface showed while a block ran, from [HeldRig.picturesPlayingUntilPast].
 *
 * @property pictures Each picture drawn, in order, with the one it settled on last, the standing one left out.
 * @property standing The picture on the surface as the block began.
 * @property opensOnStanding Whether the first copy taken was pixel for pixel [standing], and so was left out.
 * @property copiedNanos When the copy of each of [pictures] was asked for, on the clock [handed] is stamped with.
 * @property playedNanos When the player was asked to play, on the same clock, or null where the block did not say.
 * @property handed The frames media3 handed the surface meanwhile and the frames it reported dropping.
 */
internal class PlayedPictures(
  val pictures: List<TestFrame>,
  val standing: TestFrame,
  val opensOnStanding: Boolean,
  val copiedNanos: List<Long>,
  val playedNanos: Long?,
  val handed: HandedFrames,
)

/**
 * Holds [played], what the surface showed after a play from slot [from] that was paused, to being the clip's own
 * slots, drawn whole, in the order they are played.
 *
 * Each picture is matched to the export of the slot nearest it among the slots from the first of the hold [from] is
 * in to [reported]. That window is the whole of what a play can show: the hold's sample is drawn again from its first
 * slot, and a pause lands the surface on the slot the playhead reads, so nothing past it is drawn. A picture no slot
 * in it resembles is a half-drawn one, or one of the sample before the hold. The first picture has to be a slot of
 * that hold, which is the sample being drawn again and not the play carrying on from the slot after it, unless that
 * redraw was pixel for pixel the picture already standing and so never listed. The matched
 * slots then have to run forward, never back to an earlier one, and the last has to be [reported], a slot after
 * [from]. A slot missing from the run is not held against the play, since the copies can miss a frame.
 *
 * @param seekLanding Whether a seek to [from] was asked for right before the play, so its landing may be drawn first.
 * @return the slot the surface settled on.
 */
internal suspend fun HeldRig.shouldHavePlayedOn(
  played: PlayedPictures,
  from: Int,
  reported: Int,
  seekLanding: Boolean = false,
): Int {
  val pictures = played.pictures
  val hold = holdOf(from)
  val window = hold.first..reported
  // The hold's sample drawn again is pixel for pixel the picture that stood before the play, so a copy cannot tell
  // the two apart and drops it. Only then may the first picture listed be the slot right after the hold, and the
  // order of the rest still catches a play that showed a later slot before going back to the hold.
  val redrawUnseen =
    played.opensOnStanding &&
      hold.any { slot -> compareFrames(cachedExport(slot), played.standing).psnrDb >= MIN_PSNR_DB }
  val matched = pictures.map { picture -> window.maxBy { slot -> compareFrames(cachedExport(slot), picture).psnrDb } }
  val timeline = played.timeline(matched)
  withClue(timeline) {
    withClue("the play drew no picture") { pictures.isNotEmpty().shouldBeTrue() }
    pictures.zip(matched).forEach { (picture, slot) ->
      assertFramesSimilar(
        cachedExport(slot),
        picture,
        MIN_PSNR_DB,
        MIN_SSIM,
        "a picture drawn after the play is no slot of $window, its nearest being slot $slot",
      )
    }
  }
  // A seek asked for right before the play can land on the paused player first and draw [from] before the play takes
  // effect. The play then replays the hold from its first slot, as from any paused later slot of it, so that landing
  // stands before the play. A play that shows a later slot and then goes back to the hold still fails the order.
  val run =
    if (seekLanding && matched.size > 1 && matched[0] == from && matched[1] < from) matched.drop(1) else matched
  withClue("$timeline. The slots drawn after the play, in order, were $matched") {
    withClue("the first is no slot of the hold $hold, the hold's own redraw showing as the picture before") {
      val opening = if (redrawUnseen) hold.first..hold.last + 1 else hold
      (run.first() in opening).shouldBeTrue()
    }
    run.zipWithNext().all { (before, after) -> after >= before }.shouldBeTrue()
    run.last() shouldBe reported
    (reported > from).shouldBeTrue()
  }
  return matched.last()
}

// What the play did and when, for a failure to say: each copy and each frame media3 handed the surface, in
// milliseconds after the player was asked to play, with the slot each is of. A copy the surface never showed in time
// reads here as a slot media3 handed over and no copy caught, a skipped slot as one media3 never handed over.
private fun PlayedPictures.timeline(matched: List<Int>): String {
  val origin = playedNanos ?: (handed.frames.map { it.handedNanos } + copiedNanos).minOrNull() ?: 0L

  fun after(nanos: Long) = "${(nanos - origin) / NANOS_IN_MILLI} ms"
  val copies = copiedNanos.zip(matched).map { (nanos, slot) -> "slot $slot at ${after(nanos)}" }
  val frames =
    handed.frames.map { frame ->
      val slot = outputSlotOf(frame.presentationTimeUs.microseconds, FrameRate.of(FIXTURE_FRAME_RATE))
      "slot $slot (${frame.presentationTimeUs} us) at ${after(frame.handedNanos)}"
    }
  val start = if (playedNanos == null) "the first of them" else "the player was asked to play"
  return "Times are after $start. The first copy was the standing picture: $opensOnStanding. Copies asked for: " +
    "$copies. Frames media3 handed the surface: $frames. Frames media3 dropped: ${handed.dropped}"
}

private const val NANOS_IN_MILLI = 1_000_000L
