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

internal class PlayedPictures(
  val pictures: List<TestFrame>,
  val standing: TestFrame,
  val opensOnStanding: Boolean,
  val copiedNanos: List<Long>,
  val playedNanos: Long?,
  val handed: HandedFrames,
)

internal suspend fun HeldRig.shouldHavePlayedOn(
  played: PlayedPictures,
  from: Int,
  reported: Int,
  seekLanding: Boolean = false,
): Int {
  val pictures = played.pictures
  val hold = holdOf(from)
  val window = hold.first..reported
  val handedSlots =
    played.handed.frames.map { outputSlotOf(it.presentationTimeUs.microseconds, FrameRate.of(FIXTURE_FRAME_RATE)) }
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
  val run =
    if (seekLanding && matched.size > 1 && matched[0] == from && matched[1] < from) matched.drop(1) else matched
  withClue("$timeline. The slots drawn after the play, in order, were $matched") {
    withClue("media3 handed no frame after the play") { handedSlots.isNotEmpty().shouldBeTrue() }
    withClue("the first frame media3 handed after the play is no slot of the hold $hold") {
      (handedSlots.first() in hold.first.toLong()..hold.last.toLong()).shouldBeTrue()
    }
    run.zipWithNext().all { (before, after) -> after >= before }.shouldBeTrue()
    run.last() shouldBe reported
    (reported > from).shouldBeTrue()
  }
  return matched.last()
}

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
