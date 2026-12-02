package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.test.LoopingCases
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AvCompositionFrameGridTest : AvCompositionCase() {
  @Test
  fun `opens each clip's video on the slot the frame grid names`() =
    runTest {
      val resolved = threeClipsResolved()
      val laid = resolved.tracks.single().clips
      val composition = resolved.toAvComposition()

      val opens = laid.map { gridTime(it.span.start, FrameRate.of(FRAME_RATE)).asLaid() }
      composition.spans.map { it.start } shouldBe opens
      composition.spans[2].start shouldNotBe laid[2].span.start
      val video = composition.segmentsOf(AVMediaTypeVideo)
      video.map { it.start } shouldBe opens
      video.last().end shouldBe gridTime(laid.last().span.end(), FrameRate.of(FRAME_RATE)).asLaid()
    }

  @Test
  fun `leaves each audio placement where the plan laid it`() =
    runTest {
      val resolved = threeClipsResolved(trailingGain = 0.5f)
      val trailing =
        resolved.tracks
          .single()
          .clips
          .last()

      val parameters = resolved.toAvComposition().soleAudioParameters() ?: error("expected an audio mix")
      val ramp =
        parameters.rampAt(trailing.span.start + trailing.outputDuration / 2)
          ?: error("expected a ramp in the last clip")
      ramp.rangeStart shouldBe trailing.span.start.asLaid()
      ramp.rangeLength shouldBe trailing.outputDuration.asLaid()
    }

  @Test
  fun `lays every pass of a looping track onto the frame grid end to end`() =
    runTest {
      val long = fixture("apple_export_long.mp4")
      val trim = LoopingCases.BED_TRIM
      val laid =
        laidFrom(
          Duration.ZERO,
          passesCovering(LoopingCases.BED_LENGTHS, LoopingCases.PRIMARY_RUN).map { pass ->
            clip(long, Size(1280, 720), trim.start, trim.start + pass.length)
          },
        )
      val composition = loopingComposition(laid, Duration.ZERO, LoopingCases.PRIMARY_RUN, FrameRate.of(GRID_RATE))

      val opens = laid.map { gridTime(it.span.start, FrameRate.of(GRID_RATE)).asLaid() }
      composition.spans.map { it.start } shouldBe opens
      composition.spans.zipWithNext().forEach { (first, second) -> first.end shouldBe second.start }
      withClue("the last span ends at ${composition.spans.last().end}, short of the ${LoopingCases.PRIMARY_RUN} run") {
        (composition.spans.last().end >= LoopingCases.PRIMARY_RUN).shouldBeTrue()
      }
      val video = composition.segmentsOf(AVMediaTypeVideo)
      video.map { it.start } shouldBe opens
      video.last().end shouldBe gridTime(LoopingCases.PRIMARY_RUN, FrameRate.of(GRID_RATE)).asLaid()
    }

  @Test
  fun `lays no video for a clip whose ends land on the same slot`() =
    runTest {
      val resolved = sliverBetweenTwoClips()
      val laid = resolved.tracks.single().clips
      outputSlotsOf(laid[1].span, FrameRate.of(GRID_RATE)).isEmpty() shouldBe true

      val composition = resolved.toAvComposition()

      val video = composition.segmentsOf(AVMediaTypeVideo)
      video.map { it.start } shouldBe
        listOf(laid[0], laid[2]).map { gridTime(it.span.start, FrameRate.of(GRID_RATE)).asLaid() }
      video.zipWithNext().forEach { (first, second) -> first.end shouldBe second.start }
      composition.segmentsOf(AVMediaTypeAudio).map { it.start } shouldBe laid.map { it.span.start.asLaid() }
      composition.spans.map { it.attributes.inputSize } shouldBe
        listOf(laid[0], laid[2]).map { it.info.video?.displaySize }
    }

  @Test
  fun `keeps each pass on its slot when the pass runs past its source's picture`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val run = OUTLASTING * 2
      val laid =
        laidFrom(
          Duration.ZERO,
          passesCovering(listOf(OUTLASTING), run).map { pass ->
            clip(first, Size(640, 360), Duration.ZERO, pass.length, mediaDuration = OUTLASTING)
          },
        )
      val composition = loopingComposition(laid, Duration.ZERO, run, FrameRate.of(GRID_RATE))

      composition.spans.map { it.start } shouldBe laid.map { gridTime(it.span.start, FrameRate.of(GRID_RATE)).asLaid() }
      composition.spans.zipWithNext().forEach { (first, second) -> first.end shouldBe second.start }
      composition.composition.duration.toDuration() shouldBe gridTime(run, FrameRate.of(GRID_RATE)).asLaid()
    }

  @Test
  fun `opens a track's video on the slot its start lands on`() =
    runTest {
      val first = fixture("apple_export_a.mp4")

      listOf(16.milliseconds, 17.milliseconds).forEach { start ->
        val laid = laidFrom(start, listOf(clip(first, Size(640, 360), Duration.ZERO, 1.seconds)))
        val composition = loopingComposition(laid, start, start + 1.seconds)

        val opening = gridTime(start, FrameRate.of(FRAME_RATE))
        val video = composition.segmentsOf(AVMediaTypeVideo)
        video.map { Triple(it.start, it.end, it.empty) } shouldBe
          listOfNotNull(
            Triple(Duration.ZERO, opening.asLaid(), true).takeIf { opening > Duration.ZERO },
            Triple(opening.asLaid(), gridTime(laid.single().span.end(), FrameRate.of(FRAME_RATE)).asLaid(), false),
          )
        val audio = composition.segmentsOf(AVMediaTypeAudio)
        audio.first { !it.empty }.start shouldBe start.asLaid()
      }
    }

  @Test
  fun `meets every clip on one tick at a rate the timescale does not divide`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val resolved =
        resolvedComposition(
          clips =
            listOf(
              clip(first, Size(640, 360), Duration.ZERO, UNEVEN_LONG),
              imageClip(UNEVEN_SHORT),
              clip(first, Size(640, 360), Duration.ZERO, UNEVEN_LONG),
              clip(first, Size(640, 360), Duration.ZERO, UNEVEN_SHORT),
            ),
          duration = (UNEVEN_LONG + UNEVEN_SHORT) * 2,
          frameRate = FrameRate.of(UNEVEN_RATE),
        )
      val laid = resolved.tracks.single().clips

      val composition = resolved.toAvComposition()
      val video = composition.segmentsOf(AVMediaTypeVideo)

      video.map { it.start } shouldBe laid.map { gridTime(it.span.start, FrameRate.of(UNEVEN_RATE)).asLaid() }
      video.zipWithNext().forEach { (first, second) -> first.end shouldBe second.start }
      video.last().end shouldBe gridTime(laid.last().span.end(), FrameRate.of(UNEVEN_RATE)).asLaid()
      composition.spans.map { it.start } shouldBe video.map { it.start }
    }

  @Test
  fun `opens every clip on its frame's own time at 48 fps`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val resolved =
        resolvedComposition(
          clips =
            listOf(
              clip(first, Size(640, 360), Duration.ZERO, 1_030.milliseconds),
              clip(first, Size(640, 360), Duration.ZERO, 1.seconds),
            ),
          duration = 2_030.milliseconds,
          frameRate = FrameRate.of(WHOLE_TICK_RATE),
        )
      val laid = resolved.tracks.single().clips

      val composition = resolved.toAvComposition()
      val video = composition.segmentsOf(AVMediaTypeVideo)

      val frames =
        laid.map {
          frameTimeOf(outputSlotOf(it.span.start, FrameRate.of(WHOLE_TICK_RATE)), FrameRate.of(WHOLE_TICK_RATE))
        }
      listOf(composition.spans.map { it.start }, video.map { it.start }).forEach { opens ->
        opens.size shouldBe frames.size
        opens.zip(frames).forEach { (opened, frame) ->
          withClue("a clip opens at $opened, off its frame at $frame") {
            ((opened - frame).absoluteValue <= ON_THE_FRAME).shouldBeTrue()
          }
        }
      }
      val closes =
        frameTimeOf(outputSlotOf(laid.last().span.end(), FrameRate.of(WHOLE_TICK_RATE)), FrameRate.of(WHOLE_TICK_RATE))
      withClue("the video ends at ${video.last().end}") {
        ((video.last().end - closes).absoluteValue <= ON_THE_FRAME).shouldBeTrue()
      }
    }

  private suspend fun loopingComposition(
    clips: List<ResolvedClip>,
    start: Duration,
    duration: Duration,
    frameRate: FrameRate = FrameRate.of(FRAME_RATE),
  ): AvComposition = loopingResolved(clips, start, duration, frameRate).toAvComposition()

  private companion object {
    const val UNEVEN_RATE = 32

    val UNEVEN_LONG = 531_250.microseconds
    val UNEVEN_SHORT = 468_750.microseconds

    const val WHOLE_TICK_RATE = 48

    val ON_THE_FRAME = 1.microseconds
  }
}
