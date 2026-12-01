package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.videoSlots
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

/**
 * What the browser preview draws, and what it does with the frames it decoded to draw it.
 *
 * Two things are worth proving here and nowhere else. The preview lands on the frame the export
 * writes for the same composition time, which is the whole parity claim on this backend. And every
 * decoded frame is closed exactly once, because a `VideoFrame` is not promptly collected and a
 * preview holds them across event-loop turns where the export never does.
 */
class BrowserPreviewMediaTest : BrowserPreviewCase() {
  @Test
  fun aFrameIsTheOneTheExportWritesAtTheSameTime() =
    runTest {
      val source = MediaSource.Bytes(rampClip())
      val composition = compositionOf(source, Brightness(BRIGHT))
      val preview = previewOf(composition)

      try {
        for (index in PROBE_FRAMES) {
          val frame =
            withClue("no preview frame at frame $index") {
              preview.frameAt(frameTime(index)).shouldNotBeNull()
            }
          frame.size shouldBe Size(WIDTH, HEIGHT)
          frame.presentationTime shouldBe frameTime(index)

          val drawn = frame.at(x = 0.5, y = 0.5)
          val expected = ramp(index).graded(Brightness(BRIGHT))
          withClue("frame $index drew $drawn where the export writes $expected") {
            drawn.isNear(expected) shouldBe true
          }
        }
      } finally {
        preview.release()
      }
    }

  // A pass whose uniforms vary with time reads the slot's composition time at the draw, so the draw
  // has to be told where the slot sits rather than deriving it again. The gap and the clip are both
  // read, since they reach the compositor through different entry points.
  @Test
  fun everyDrawnSlotTellsTheCompositorWhereItSits() =
    runTest {
      val preview = previewOf(lateComposition(Fill.Black))

      try {
        val filled = withClue("no preview frame in the gap") { preview.frameAt(frameTime(GAP_PROBE)).shouldNotBeNull() }
        preview.drawnAtUs?.microseconds shouldBe filled.presentationTime

        val drawn =
          withClue("no preview frame in the clip") {
            preview.frameAt(frameTime(LATE_SLOTS + CLIP_PROBE)).shouldNotBeNull()
          }
        preview.drawnAtUs?.microseconds shouldBe drawn.presentationTime
      } finally {
        preview.release()
      }
    }

  @Test
  fun aParameterSwapChangesThePixelsAndKeepsTheDecodedFrames() =
    runTest {
      val source = MediaSource.Bytes(rampClip())
      val dim = compositionOf(source, Brightness(DIM))
      val bright = compositionOf(source, Brightness(BRIGHT))
      val preview = previewOf(dim)

      try {
        preview.fillAhead(Duration.ZERO)
        val before = preview.frameAt(frameTime(PROBE_FRAMES.first())).shouldNotBeNull()
        val held = preview.buffered

        withClue("the swap was refused") { preview.updateParameters(resolve(bright), bright) shouldBe true }

        val after = preview.frameAt(frameTime(PROBE_FRAMES.first())).shouldNotBeNull()
        preview.buffered shouldBe held
        withClue("the grade change reached no pixel") {
          (after.at(x = 0.5, y = 0.5).red > before.at(x = 0.5, y = 0.5).red) shouldBe true
        }
      } finally {
        preview.release()
      }
    }

  // The export writes the fill until a late primary starts, so the preview draws it there too, and
  // a frame after the start is the one that far into the clip rather than that far into the
  // composition. Both are read in the middle of their run.
  @Test
  fun aPrimaryThatStartsLateShowsTheFillUntilItDoes() =
    runTest {
      val preview = previewOf(lateComposition(Fill.Solid(PURPLE_ARGB)))

      try {
        val gap = frameTime(GAP_PROBE)
        val filled = withClue("no preview frame in the gap") { preview.frameAt(gap).shouldNotBeNull() }
        filled.presentationTime shouldBe gap
        withClue("the gap drew ${filled.at(0.5, 0.5)}") { filled.at(x = 0.5, y = 0.5).isNear(PURPLE_RGB) shouldBe true }

        // Nothing is decoded in the gap, so a relaxed seek stays put and the look-ahead reads the
        // clip that comes next.
        preview.syncSampleAt(gap) shouldBe gap
        preview.fillAhead(gap)
        withClue("the look-ahead decoded nothing ahead of the clip") { (preview.buffered > 0) shouldBe true }

        val into = frameTime(LATE_SLOTS + CLIP_PROBE)
        val drawn = withClue("no preview frame after the start") { preview.frameAt(into).shouldNotBeNull() }
        drawn.presentationTime shouldBe into
        withClue("the clip drew ${drawn.at(0.5, 0.5)} where its frame $CLIP_PROBE is ${ramp(CLIP_PROBE)}") {
          drawn.at(x = 0.5, y = 0.5).isNear(ramp(CLIP_PROBE)) shouldBe true
        }
      } finally {
        preview.release()
      }
    }

  // A start between two slots leaves the gap the export writes, fifteen slots here, so the grid slot
  // just short of the start is already the clip's opening frame, and every frame of the clip reports
  // the slot the export writes it on rather than the time the clip was laid at. A relaxed seek into
  // the clip lands on that same opening slot rather than on the fill in front of it.
  @Test
  fun aPrimaryThatStartsBetweenTwoSlotsOpensWhereTheExportDoes() =
    runTest {
      val preview = previewOf(lateComposition(Fill.Solid(PURPLE_ARGB), start = OFF_GRID_START))
      val lead = outputSlotOf(OFF_GRID_START, FrameRate.of(FRAME_RATE))

      try {
        val filled = withClue("no preview frame in the gap") { preview.frameAt(frameTime(GAP_PROBE)).shouldNotBeNull() }
        withClue("the gap drew ${filled.at(0.5, 0.5)}") { filled.at(x = 0.5, y = 0.5).isNear(PURPLE_RGB) shouldBe true }

        // Ten milliseconds short of the start and a whole slot past the last gap frame.
        val shortOfStart = outputSlotTime(lead, FrameRate.of(FRAME_RATE))
        withClue("the probe at $shortOfStart is not short of $OFF_GRID_START") {
          (shortOfStart < OFF_GRID_START) shouldBe true
        }
        val opening = withClue("no preview frame at $shortOfStart") { preview.frameAt(shortOfStart).shouldNotBeNull() }
        opening.presentationTime shouldBe shortOfStart
        withClue("$shortOfStart drew ${opening.at(0.5, 0.5)} where the clip opens on ${ramp(0)}") {
          opening.at(x = 0.5, y = 0.5).isNear(ramp(0)) shouldBe true
        }
        // The clip's own sync sample sits after this position, so a relaxed seek has nowhere earlier
        // to go and stays put.
        val shortSeek = preview.syncSampleAt(shortOfStart)
        withClue("a relaxed seek to $shortOfStart moved forward to $shortSeek") {
          (shortSeek <= shortOfStart) shouldBe true
        }

        val inClip = OFF_GRID_START + frameTime(CLIP_PROBE)
        val onGrid = outputSlotOf(inClip, FrameRate.of(FRAME_RATE))
        val drawn = withClue("no preview frame at $inClip") { preview.frameAt(inClip).shouldNotBeNull() }
        drawn.presentationTime shouldBe outputSlotTime(onGrid, FrameRate.of(FRAME_RATE))
        val into = (onGrid - lead).toInt()
        withClue("$inClip drew ${drawn.at(0.5, 0.5)} where the clip's frame $into is ${ramp(into)}") {
          drawn.at(x = 0.5, y = 0.5).isNear(ramp(into)) shouldBe true
        }

        val seek = preview.syncSampleAt(inClip)
        withClue("a relaxed seek to $inClip missed the slot the clip opens on") {
          seek shouldBe opening.presentationTime
        }
        val landed = withClue("no preview frame at $seek") { preview.frameAt(seek).shouldNotBeNull() }
        withClue("a relaxed seek landed on $seek and drew ${landed.at(0.5, 0.5)} where the clip opens on ${ramp(0)}") {
          landed.at(x = 0.5, y = 0.5).isNear(ramp(0)) shouldBe true
        }
      } finally {
        preview.release()
      }
    }

  // A first clip trimmed between two slots gives up the slot its end rounds past, so the frame just
  // after its end is already the next clip's first. Both frames either side of the seam report the
  // shared grid's own time for their slot, and the one before it sits between two whole microseconds.
  @Test
  fun aSeamBetweenTwoSlotsDrawsTheNextClipOnTheSlotTheGridGivesIt() =
    runTest {
      val first =
        makeClip(
          width = WIDTH,
          height = HEIGHT,
          frames = SEAM_SOURCE_FRAMES,
          frameRate = FrameRate.of(FRAME_RATE),
          color = Rgb.Green,
        )
      val composition =
        Composition(
          tracks =
            listOf(
              Track(
                listOf(
                  Clip(MediaSource.Bytes(first), trim = TimeRange(Duration.ZERO, OFF_GRID_SEAM)),
                  Clip(MediaSource.Bytes(rampClip())),
                ),
              ),
            ),
          audio = AudioSpec.Remove,
        )
      val preview = previewOf(composition)
      val seam = outputSlotOf(OFF_GRID_SEAM, FrameRate.of(FRAME_RATE))

      try {
        val opening =
          withClue("no preview frame at $OFF_GRID_SEAM") {
            preview.frameAt(OFF_GRID_SEAM).shouldNotBeNull()
          }
        opening.presentationTime shouldBe outputSlotTime(seam, FrameRate.of(FRAME_RATE))
        withClue("$OFF_GRID_SEAM drew ${opening.at(0.5, 0.5)} where the second clip opens on ${ramp(0)}") {
          opening.at(x = 0.5, y = 0.5).isNear(ramp(0)) shouldBe true
        }

        val lastOfFirst = outputSlotTime(seam - 1, FrameRate.of(FRAME_RATE))
        val closing = withClue("no preview frame at $lastOfFirst") { preview.frameAt(lastOfFirst).shouldNotBeNull() }
        closing.presentationTime shouldBe lastOfFirst
        withClue("$lastOfFirst drew ${closing.at(0.5, 0.5)} where the first clip is ${Rgb.Green}") {
          closing.at(x = 0.5, y = 0.5).isNear(Rgb.Green) shouldBe true
        }
      } finally {
        preview.release()
      }
    }

  // A blurred fill has nothing to blur in the gap, so the gap is its plain black even straight after
  // a letterboxed frame ran the background passes through the same compositor.
  @Test
  fun aBlurredFillLeavesTheGapBlack() =
    runTest {
      val filler = makeClip(width = WIDTH, height = HEIGHT, frames = SHORT_FRAMES, frameRate = FrameRate.of(FRAME_RATE))
      val wide =
        makeClip(
          width = WIDTH,
          height = HEIGHT / 2,
          frames = SHORT_FRAMES,
          frameRate = FrameRate.of(FRAME_RATE),
          color = Rgb.Red,
        )
      val preview = previewOf(lateComposition(Fill.Blur, clips = listOf(filler, wide)))

      try {
        val letterboxed = preview.frameAt(frameTime(LATE_SLOTS + SHORT_FRAMES + WIDE_PROBE)).shouldNotBeNull()
        val bar = letterboxed.at(x = 0.5, y = BAR)
        withClue("the bar read $bar, so the background passes never ran") { !bar.isNear(Rgb.Black) shouldBe true }

        val filled = preview.frameAt(frameTime(GAP_PROBE)).shouldNotBeNull()
        withClue("the gap drew ${filled.at(0.5, 0.5)}") { filled.at(x = 0.5, y = 0.5).isNear(Rgb.Black) shouldBe true }
      } finally {
        preview.release()
      }
    }

  // A bed that outlasts the primary leaves a tail the export holds the primary's last frame over. A position in its
  // middle draws that frame at the last covered slot's time, as the export does, and reports the slot it was asked
  // for, which is where the export writes it. The playhead sitting on the duration reports the last slot the file has.
  @Test
  fun aSlotInTheHeldTailDrawsThePrimarysLastFrameWhereTheExportWritesIt() =
    runTest {
      val preview = previewOf(heldTailComposition())

      try {
        val tail = preview.resolved.heldTail
        withClue("a bed of $BED_FRAMES frames under a shorter primary left no tail") { tail.isEmpty() shouldBe false }
        val lastCovered = outputSlotTime(tail.first - 1, FrameRate.of(FRAME_RATE))
        val middle = outputSlotTime((tail.first + tail.last) / 2, FrameRate.of(FRAME_RATE))

        val held = withClue("no preview frame at $middle") { preview.frameAt(middle).shouldNotBeNull() }
        held.presentationTime shouldBe middle
        preview.drawnAtUs?.microseconds shouldBe lastCovered
        withClue("$middle drew ${held.at(0.5, 0.5)} where the primary closes on ${ramp(FRAMES - 1)}") {
          held.at(x = 0.5, y = 0.5).isNear(ramp(FRAMES - 1)) shouldBe true
        }

        val end =
          withClue("no preview frame at the duration") {
            preview.frameAt(preview.resolved.duration).shouldNotBeNull()
          }
        end.presentationTime shouldBe outputSlotTime(preview.resolved.videoSlots - 1, FrameRate.of(FRAME_RATE))
      } finally {
        preview.release()
      }
    }

  private suspend fun lateComposition(
    fill: Fill,
    start: Duration = frameTime(LATE_SLOTS),
    clips: List<ByteArray>? = null,
  ): Composition =
    Composition(
      tracks = listOf(Track((clips ?: listOf(rampClip())).map { Clip(MediaSource.Bytes(it)) }, start = start)),
      audio = AudioSpec.Remove,
      fill = fill,
    )

  // The middle of the clip tells a one to one read from the shared one, where both ends would agree.
  @Test
  fun aSeekMidClipAtASpeedDrawsTheSourceFrameTheSharedFunctionsName() =
    runTest {
      SPEEDS.forEach { speed ->
        val source = MediaSource.Bytes(rampClip())
        val composition =
          Composition(tracks = listOf(Track(listOf(Clip(source, speed = speed)))), audio = AudioSpec.Remove)
        val preview = previewOf(composition)

        try {
          val clip =
            preview.resolved.tracks
              .first()
              .clips
              .first()
          val slot = outputSlotOf(clip.outputDuration / 2, FrameRate.of(FRAME_RATE))
          val at = outputSlotTime(slot, FrameRate.of(FRAME_RATE))
          val index = (clip.sourceTimeAt(at).toDouble(DurationUnit.SECONDS) * FRAME_RATE).roundToInt()

          val drawn = withClue("no preview frame at $at") { preview.frameAt(at).shouldNotBeNull() }

          withClue("at speed $speed $at drew ${drawn.at(0.5, 0.5)} where source frame $index is ${ramp(index)}") {
            drawn.at(x = 0.5, y = 0.5).isNear(ramp(index)) shouldBe true
          }
        } finally {
          preview.release()
        }
      }
    }

  // A 20 fps source on a 30 fps grid puts slot 4 at 133 ms, between frame 2 at 100 ms and frame 3 at 150 ms. The export
  // draws the nearer one, and a read of the frame at or before that time would draw the other.
  @Test
  fun aReadAtSpeedOneDrawsTheNearerFrameTheWayTheExportDoes() =
    runTest {
      val source =
        MediaSource.Bytes(
          makeClip(
            width = WIDTH,
            height = HEIGHT,
            frames = FRAMES,
            frameRate = FrameRate.of(SPARSE_RATE),
          ) { index, _ -> ramp(index) },
        )
      val composition = compositionOf(source)
      val preview = resolve(composition, FrameRate.of(FRAME_RATE)).toBrowserPreview(composition)

      try {
        val drawn = preview.frameAt(outputSlotTime(4, FrameRate.of(FRAME_RATE))).shouldNotBeNull().at(x = 0.5, y = 0.5)

        withClue("slot 4 drew $drawn where source frame 3 is ${ramp(3)}") { drawn.isNear(ramp(3)) shouldBe true }
      } finally {
        preview.release()
      }
    }

  private companion object {
    const val DIM = 0.4f
    const val BRIGHT = 1.6f

    // Fifteen slots and three tenths of another.
    val OFF_GRID_START = 510.milliseconds

    // Thirty slots and three tenths of another, cut from a clip long enough to carry it.
    val OFF_GRID_SEAM = 1_010.milliseconds
    const val SEAM_SOURCE_FRAMES = 45

    // Two short clips, the second half as tall as the output, probed in its middle and in its top bar.
    const val SHORT_FRAMES = 12

    const val PURPLE_ARGB = 0xFFA060C8.toInt()
    val PURPLE_RGB = Rgb(0xA0, 0x60, 0xC8)
  }
}
