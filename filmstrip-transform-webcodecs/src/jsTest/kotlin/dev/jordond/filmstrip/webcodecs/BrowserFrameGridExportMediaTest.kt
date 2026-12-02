package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.sourceOffsetAt
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeWithinPercentageOf
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/**
 * Exports read for which frame is written on each slot of the output frame grid.
 *
 * Covers late and off grid starts, held last frames, resampled rates and clips at speed.
 */
class BrowserFrameGridExportMediaTest : BrowserExportCase() {
  // Fifteen slots and three tenths of another. The gap rounds to the nearer slot, so its last frame
  // and the clip's first never land on the same timestamp in the file.
  @Test
  fun aPrimaryThatStartsBetweenTwoSlotsWritesEveryFrameOnce() = runTest { assertOpensOnTheFill(OFF_GRID_START) }

  // Exactly half a slot in. A clip opened at the start itself puts every frame half a tick off the
  // file's timescale, and the muxer rounds some of them onto the tick of the frame before.
  @Test
  fun aPrimaryThatStartsHalfASlotInWritesEveryFrameOnce() =
    runTest {
      assertOpensOnTheFill(HALF_SLOT_START, frameRate = FrameRate.of(GRID_FRAME_RATE), clipFrames = GRID_CLIP_FRAMES)
    }

  // A clip trimmed between two slots holds only the slots its span rounds onto, so its last frame and
  // the next clip's first never share a slot and nothing is left between them. One length ends a
  // quarter of a slot short of half way and the other a quarter past it.
  @Test
  fun anOffGridClipMeetsTheNextWithoutAGapOrACollision() =
    runTest {
      OFF_GRID_LENGTHS.forEach { length -> assertMeetsTheNext(length) }
    }

  /**
   * Exports a green clip trimmed to [length] with a red clip a second long after it, then checks the file holds one
   * frame on every slot of the grid, the slots either side of the seam each from their own clip, and each clip's color
   * in its middle.
   */
  private suspend fun assertMeetsTheNext(length: Duration) {
    val green = makeClip(frames = GRID_CLIP_FRAMES, frameRate = FrameRate.of(GRID_FRAME_RATE), color = Rgb.Green)
    val red = makeClip(frames = GRID_FRAME_RATE, frameRate = FrameRate.of(GRID_FRAME_RATE), color = Rgb.Red)
    val composition =
      Composition(
        tracks =
          listOf(
            Track(
              listOf(
                Clip(MediaSource.Bytes(green), trim = TimeRange(Duration.ZERO, length)),
                Clip(MediaSource.Bytes(red)),
              ),
            ),
          ),
        audio = AudioSpec.Remove,
      )
    val spec = ExportSpec(frameRate = FrameRate.of(GRID_FRAME_RATE))
    val engine = browserEngine()

    val resolved = engine.resolve(composition, spec).shouldBeInstanceOf<ResolveResult.Resolved>().composition
    val frames = decodeFrames(outputOf(exportWith(engine, planWith(engine, composition, spec))))

    withClue("a first clip of $length wrote ${frames.size} frames") {
      frames.size shouldBe outputSlotOf(resolved.duration, FrameRate.of(GRID_FRAME_RATE)).toInt()
    }
    assertEveryFrameHoldsItsOwnSlot(frames, FrameRate.of(GRID_FRAME_RATE))

    val seam = outputSlotOf(length, FrameRate.of(GRID_FRAME_RATE)).toInt()
    val before = frames[seam - 1].at(x = 0.5, y = 0.5)
    withClue("slot ${seam - 1}, the last before a seam at $length, drew $before") {
      before.isNear(Rgb.Green) shouldBe true
    }
    val after = frames[seam].at(x = 0.5, y = 0.5)
    withClue("slot $seam, the first after a seam at $length, drew $after") { after.isNear(Rgb.Red) shouldBe true }

    val second =
      resolved.tracks
        .first()
        .clips
        .last()
    val inFirst = frames.nearestTo(micros(length / 2)).at(x = 0.5, y = 0.5)
    withClue("the middle of the first clip was $inFirst") { inFirst.isNear(Rgb.Green) shouldBe true }
    val inSecond = frames.nearestTo(micros(second.span.start + second.outputDuration / 2)).at(x = 0.5, y = 0.5)
    withClue("the middle of the second clip was $inSecond") { inSecond.isNear(Rgb.Red) shouldBe true }
  }

  // A pass trimmed to 1.030 seconds covers twenty six slots, so its last slot runs on to 1.040 and past
  // the end of the window it reads. That slot holds the pass's last frame, the only red one, and the
  // pass laid after it opens on its first again.
  @Test
  fun aSlotThatRunsPastTheEndOfAPassHoldsItsLastFrame() =
    runTest {
      val bytes =
        makeClip(frames = PAST_END_FRAMES, frameRate = FrameRate.of(GRID_FRAME_RATE)) { index, _ ->
          if (index == PAST_END_FRAMES - 1) Rgb.Red else Rgb.Green
        }
      val pass = Clip(MediaSource.Bytes(bytes), trim = TimeRange(Duration.ZERO, PAST_END_TRIM))
      val composition = Composition(tracks = listOf(Track(listOf(pass, pass))), audio = AudioSpec.Remove)
      val spec = ExportSpec(frameRate = FrameRate.of(GRID_FRAME_RATE))
      val engine = browserEngine()

      val resolved = engine.resolve(composition, spec).shouldBeInstanceOf<ResolveResult.Resolved>().composition
      val frames = decodeFrames(outputOf(exportWith(engine, planWith(engine, composition, spec))))

      frames.size shouldBe outputSlotOf(resolved.duration, FrameRate.of(GRID_FRAME_RATE)).toInt()
      assertEveryFrameHoldsItsOwnSlot(frames, FrameRate.of(GRID_FRAME_RATE))
      resolved.tracks.first().clips.forEach { laid ->
        val slots = outputSlotsOf(laid.span, FrameRate.of(GRID_FRAME_RATE))
        val opening = frames[slots.first.toInt()].at(x = 0.5, y = 0.5)
        withClue("the pass at ${laid.span.start} opened on $opening") { opening.isNear(Rgb.Green) shouldBe true }
        val closing = frames[slots.last.toInt()].at(x = 0.5, y = 0.5)
        withClue("the pass at ${laid.span.start} closed on $closing") { closing.isNear(Rgb.Red) shouldBe true }
      }
    }

  // A bed that outlasts the picture sets the composition's length, and the file carries a frame on every slot of it.
  // Past the primary's last covered slot each one is that slot's frame again, the only red one the primary has.
  @Test
  fun aBedThatOutlastsThePrimaryHoldsItsLastFrameToTheEnd() =
    runTest {
      val (frames, tail) = exportUnderABed()

      heldProbes(tail).forEach { slot ->
        val color = frames[slot].at(x = 0.5, y = 0.5)
        withClue("slot $slot of a tail over $tail drew $color, and the primary ends on red") {
          color.isNear(Rgb.Red) shouldBe true
        }
      }
    }

  // The composition's effects are part of the frame that freezes. The last covered slot is graded, and every slot of
  // the tail reads the same as it rather than as the ungraded source.
  @Test
  fun aCompositionEffectHoldsWithTheFrameItGraded() =
    runTest {
      val (frames, tail) = exportUnderABed(effects = listOf(Brightness(HALF_BRIGHTNESS)))

      val closing = frames[tail.first.toInt() - 1].at(x = 0.5, y = 0.5)
      val graded = Rgb.Red.graded(Brightness(HALF_BRIGHTNESS))
      withClue("the last covered slot drew $closing, and the primary's red graded is $graded") {
        closing.isNear(graded) shouldBe true
      }
      heldProbes(tail).forEach { slot ->
        val color = frames[slot].at(x = 0.5, y = 0.5)
        withClue("slot $slot of a tail over $tail drew $color, and the last covered slot drew $closing") {
          color.isNear(closing, tolerance = HELD_TOLERANCE) shouldBe true
        }
      }
    }

  /**
   * Exports a primary a second long, whose last frame alone is red, over a bed [BED_FRAMES] frames long on an audio
   * track of its own, with [effects] on the composition. Checks the file holds one frame on every slot the composition
   * covers and hands back the decoded frames with the held tail they were read against.
   *
   * The bed's source carries no audio, so nothing is mixed and the bed does no more than set how long the composition
   * runs.
   */
  private suspend fun exportUnderABed(effects: List<EffectSpec> = emptyList()): Pair<List<OutputFrame>, LongRange> {
    val primary =
      makeClip(frames = GRID_FRAME_RATE, frameRate = FrameRate.of(GRID_FRAME_RATE)) { index, _ ->
        if (index == GRID_FRAME_RATE - 1) Rgb.Red else Rgb.Green
      }
    val bed = makeClip(frames = BED_FRAMES, frameRate = FrameRate.of(GRID_FRAME_RATE))
    val composition =
      Composition(
        tracks =
          listOf(
            Track(listOf(Clip(MediaSource.Bytes(primary)))),
            Track(listOf(Clip(MediaSource.Bytes(bed))), content = TrackContent.Audio),
          ),
        effects = effects,
        audio = AudioSpec.Remove,
      )
    val spec = ExportSpec(frameRate = FrameRate.of(GRID_FRAME_RATE))
    val engine = browserEngine()

    val resolved = engine.resolve(composition, spec).shouldBeInstanceOf<ResolveResult.Resolved>().composition
    val tail = resolved.heldTail
    withClue("a bed of $BED_FRAMES frames under a shorter primary left no tail") { tail.isEmpty() shouldBe false }
    val frames = decodeFrames(outputOf(exportWith(engine, planWith(engine, composition, spec))))

    withClue("a tail over $tail wrote ${frames.size} frames") { frames.size shouldBe resolved.videoSlots.toInt() }
    assertEveryFrameHoldsItsOwnSlot(frames, FrameRate.of(GRID_FRAME_RATE))
    return frames to tail
  }

  /**
   * The slots a held tail is read on: the last one the primary covers, then the tail's first, its middle and its last.
   */
  private fun heldProbes(tail: LongRange): List<Int> =
    listOf(tail.first - 1, tail.first, (tail.first + tail.last) / 2, tail.last).map { it.toInt() }

  @Test
  fun aRequestedFrameRateResamples() =
    runTest {
      val bytes = makeClip(frames = 12, frameRate = FrameRate.of(30))
      val spec =
        ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None, frameRate = FrameRate.of(15))
      val success = exportOf(compositionOf(MediaSource.Bytes(bytes)), MediaSink.Uri(""), spec)

      success.info.video
        .shouldNotBeNull()
        .frameRate shouldBe FrameRate.of(15)
      // Twelve frames at thirty is four hundred milliseconds, which is six slots at fifteen.
      decodeFrames(outputOf(success)).size shouldBe 6
    }

  @Test
  fun theSourceFrameRateIsProbedRatherThanAssumed() =
    runTest {
      val bytes = makeClip(frames = 12, frameRate = FrameRate.of(20))
      val success = exportOf(compositionOf(MediaSource.Bytes(bytes)), MediaSink.Uri(""))

      val rate =
        success.info.video
          .shouldNotBeNull()
          .frameRate
          .shouldNotBeNull()
      withClue("the export ran at $rate, and the source runs at 20") {
        (abs(rate.toDouble() - 20.0) <= RATE_TOLERANCE) shouldBe true
      }
      // A rate that defaulted to thirty would ask for eighteen frames out of a twelve frame source.
      decodeFrames(outputOf(success)).size shouldBe 12
    }

  // Length and pitch are the contract at a speed. The level is read as RMS because a stretch that overlaps grains may
  // move a single tone's peak, and the other backends do too. What the encoder adds to a file's length is read off the
  // same clip at speed 1, so the comparison is between two trims and not against the encoder.
  @Test
  fun aSpedClipKeepsItsPitchAndLengthThroughAnAudioOnlyExport() =
    runTest {
      listOf(1.0 / 32.0 to 500.milliseconds, 0.7 to 1500.milliseconds, 1.5 to 2.seconds, 32.0 to 16.seconds)
        .forEach { (speed, trim) ->
          val bytes = makeClipWithAudio(frames = (trim.toDouble(DurationUnit.SECONDS) * 30).roundToInt() + 3)
          val spec = autoAudioSpec()
          val unity = exportedAudio(bytes, trim, 1.0, AudioSpec.AudioOnly, spec)

          val audio = exportedAudio(bytes, trim, speed, AudioSpec.AudioOnly, spec)

          withClue("at speed $speed") {
            audio.assertLengthAgainst(unity, trim, speed)
            audio.samples.dominantHz(audio.sampleRate) shouldBe (TONE_HZ plusOrMinus DOMINANT_STEP_HZ)
            audio.middleRms().shouldBeWithinPercentageOf(unity.middleRms(), RMS_PERCENT)
          }
        }
    }

  @Test
  fun aSpedClipWritesTheAudioAndFrameCountTheSharedFunctionsName() =
    runTest {
      listOf(0.7, 1.5).forEach { speed ->
        val bytes = makeClipWithAudio(frames = 60, frameRate = FrameRate.of(30))
        val trim = TRIM_END - TRIM_START
        val spec = autoAudioSpec()
        val unity = exportedAudio(bytes, trim, 1.0, AudioSpec.Keep, spec, from = TRIM_START)

        val composition = speedComposition(bytes, trim, speed, AudioSpec.Keep, from = TRIM_START)
        val success = exportOf(composition, MediaSink.Uri(""), spec)
        shouldCarryAudioIn(success, plannedAudioOf(composition, spec))
        val output = outputOf(success)

        val audio = decodeAudioSamples(output)
        withClue("at speed $speed") {
          audio.assertLengthAgainst(unity, trim, speed)
          audio.samples.dominantHz(audio.sampleRate) shouldBe (TONE_HZ plusOrMinus DOMINANT_STEP_HZ)
          val laid = TimeRange.of(Duration.ZERO, outputLengthOf(trim, speed))
          decodeFrames(output).size shouldBe outputSlotsOf(laid, FrameRate.of(30)).count()
        }
      }
    }

  // The middle of the clip tells a one to one walk from the shared one, where the opening frame would agree.
  @Test
  fun aSpedClipWritesTheSourceFrameTheSharedFunctionsName() =
    runTest {
      listOf(0.7, 1.5).forEach { speed ->
        val bytes =
          makeClip(width = 64, height = 64, frames = 60, frameRate = FrameRate.of(30)) { index, _ -> speedRamp(index) }
        val composition =
          Composition(
            tracks = listOf(Track(listOf(Clip(MediaSource.Bytes(bytes), speed = speed)))),
            audio = AudioSpec.Remove,
          )

        val frames = decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""))))

        val middle = frames[frames.size / 2]
        val source = sourceOffsetAt(middle.timestampUs.microseconds, speed).toDouble(DurationUnit.SECONDS)
        val expected = speedRamp((source * 30).roundToInt())
        withClue("at speed $speed the frame at ${middle.timestampUs} drew ${middle.at(0.5, 0.5)} and not $expected") {
          middle.at(x = 0.5, y = 0.5).isNear(expected) shouldBe true
        }
      }
    }

  private fun speedRamp(index: Int): Rgb = Rgb(20 + index * 3, 20 + index, 255 - index * 3)

  private suspend fun exportedAudio(
    bytes: ByteArray,
    trim: Duration,
    speed: Double,
    audio: AudioSpec,
    spec: ExportSpec,
    from: Duration = Duration.ZERO,
  ): DecodedSamples =
    decodeAudioSamples(outputOf(exportOf(speedComposition(bytes, trim, speed, audio, from), MediaSink.Uri(""), spec)))

  private fun speedComposition(
    bytes: ByteArray,
    trim: Duration,
    speed: Double,
    audio: AudioSpec,
    from: Duration = Duration.ZERO,
  ): Composition =
    Composition(
      tracks =
        listOf(
          Track(listOf(Clip(MediaSource.Bytes(bytes), trim = TimeRange(from, from + trim), speed = speed))),
        ),
      audio = audio,
    )

  private fun DecodedSamples.assertLengthAgainst(
    unity: DecodedSamples,
    trim: Duration,
    speed: Double,
  ) {
    val added = unity.durationUs - trim.toDouble(DurationUnit.MICROSECONDS)
    val expected = outputLengthOf(trim, speed).toDouble(DurationUnit.MICROSECONDS) + added
    durationUs shouldBe (expected plusOrMinus ENCODER_SLACK_US)
  }

  private fun DecodedSamples.middleRms(): Double = samples.rms(samples.size / 4, samples.size * 3 / 4)

  private companion object {
    const val TONE_HZ = 440.0
    const val RMS_PERCENT = 20.0

    // A slot runs forty milliseconds at twenty five frames a second. A start of twenty is exactly half
    // of one, and a clip of 1.010 or 1.030 seconds ends a quarter of a slot either side of half way.
    const val GRID_FRAME_RATE = 25
    const val GRID_CLIP_FRAMES = 50
    val HALF_SLOT_START = 20.milliseconds
    val OFF_GRID_LENGTHS = listOf(1_010.milliseconds, 1_030.milliseconds)

    // Twenty six frames at twenty five a second run to 1.040 seconds, and a trim of 1.030 ends inside
    // the last of them.
    const val PAST_END_FRAMES = 26
    val PAST_END_TRIM = 1_030.milliseconds

    // Three seconds at twenty five frames a second, under a primary of one.
    const val BED_FRAMES = 75

    // Every held slot goes through the encoder again, so the same picture comes back a level or two apart from one
    // frame to the next.
    const val HELD_TOLERANCE = 8
  }
}
