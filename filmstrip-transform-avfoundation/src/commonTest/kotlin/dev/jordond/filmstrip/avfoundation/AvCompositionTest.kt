package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import dev.jordond.filmstrip.transform.internal.heldTail
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The lowering from a resolved composition onto AVFoundation.
 *
 * Span tiling is the thing worth asserting here. A gap or an overlap between two spans fails the
 * render with `AVErrorInvalidVideoComposition`, which names no clip and no time, so it has to be
 * caught where the spans are built, not where they are used.
 */
@OptIn(ExperimentalForeignApi::class)
class AvCompositionTest : AvCompositionCase() {
  @Test
  fun `tiles the timeline with no gap and no overlap`() =
    runTest {
      val composition = threeClips()

      val spans = composition.spans
      spans.size shouldBe 3
      spans.first().start shouldBe Duration.ZERO
      spans.zipWithNext().forEach { (first, second) ->
        first.end shouldBe second.start
      }
    }

  // A pass used to be laid whole and only then measured against the end, so a track handed a
  // composition longer than its own laid run opened another pass and ran the file past it. The
  // plan's duration is deliberately past the laid run here, which is what that loop read. The
  // time past the run is held on the last pass's last frame rather than laid as another pass.
  @Test
  fun `lays one span per pass of a looping track and stops where the laid list ends`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val laid =
        laidFrom(
          BED_START,
          listOf(1_100.milliseconds, 1_100.milliseconds, 1_100.milliseconds, 800.milliseconds)
            .map { length -> clip(first, Size(640, 360), 200.milliseconds, 200.milliseconds + length) },
        )
      val run = laid.fold(Duration.ZERO) { total, clip -> total + clip.outputDuration }
      val resolved = loopingResolved(laid, start = BED_START, duration = BED_START + run + BEYOND_THE_RUN)
      val composition = resolved.toAvComposition()

      composition.spans.size shouldBe laid.size
      composition.spans.first().start shouldBe BED_START
      composition.spans.zipWithNext().forEach { (first, second) -> first.end shouldBe second.start }
      composition.spans.last().heldFrom shouldBe outputSlotTime(resolved.heldTail.first - 1, FrameRate.of(FRAME_RATE))
      composition.composition.duration.toDuration() shouldBe
        outputSlotTime(resolved.heldTail.last + 1, FrameRate.of(FRAME_RATE)).asLaid()
    }

  @Test
  fun `runs the last span to the composition's own duration`() =
    runTest {
      val composition = threeClips()

      val whole = composition.composition.duration.toDuration()
      withClue("the last span ends at ${composition.spans.last().end} and the composition runs to $whole") {
        (composition.spans.last().end >= whole).shouldBeTrue()
      }
    }

  // Every clip's effects were resolved against that clip's own frame, so the attributes a span
  // carries have to be that frame, never the output's.
  @Test
  fun `measures each span against its own clip's frame`() =
    runTest {
      val composition = threeClips()

      composition.spans[0].attributes.inputSize shouldBe Size(640, 360)
      composition.spans[1].attributes.inputSize shouldBe Size(480, 270)
      composition.spans.forEach { it.attributes.outputSize shouldBe OUTPUT }
    }

  @Test
  fun `covers every instant of the timeline with exactly one span`() =
    runTest {
      val composition = threeClips()

      val whole = composition.composition.duration.toDuration()
      var probe = Duration.ZERO
      while (probe < whole) {
        composition.spans.count { it.covers(probe) } shouldBe 1
        probe += PROBE_STEP
      }
    }

  // The clip covering no slot has no span, so a swap that paired spans with clips by position alone would hand the
  // last span the middle clip's frame, or refuse the swap for holding one span fewer than there are clips.
  @Test
  fun `keeps each span on its own clip across a swap when a clip lays no video`() =
    runTest {
      val resolved = sliverBetweenTwoClips()
      val laid = resolved.tracks.single().clips
      val composition = resolved.toAvComposition()

      composition.chain?.updateParameters(resolved)

      composition.spans.map { it.attributes.inputSize } shouldBe
        listOf(laid[0], laid[2]).map { it.info.video?.displaySize }
    }

  // A still holds no track of any type, so an empty range would leave an image-only composition
  // with no duration at all and nothing able to open it.
  @Test
  fun `gives an image clip a real slot on the timeline`() =
    runTest {
      val composition = resolved(listOf(imageClip(PHOTO)), PHOTO)

      composition.composition.duration.toDuration() shouldBe PHOTO
      composition.spans.single().still shouldBe MediaSource.Image(PHOTO_IMAGE, PHOTO)
      composition.spans.single().start shouldBe Duration.ZERO
    }

  // A trailing empty range is discarded, so a still last in the sequence used to lose its time off
  // the end of the timeline.
  @Test
  fun `keeps an image clip's slot when it is last`() =
    runTest {
      val first = fixture("apple_export_a.mp4")

      val composition =
        resolved(
          clips = listOf(clip(first, Size(640, 360), Duration.ZERO, 1.seconds), imageClip(PHOTO)),
          duration = 1.seconds + PHOTO,
        )

      composition.composition.duration.toDuration() shouldBe 1.seconds + PHOTO
      composition.spans.size shouldBe 2
      composition.spans.first().still shouldBe null
      composition.spans.last().still shouldBe MediaSource.Image(PHOTO_IMAGE, PHOTO)
      composition.spans.last().start shouldBe 1.seconds
    }

  // A swap rebuilds the spans over the slots they already hold, and a still dropped on the way
  // would leave a preview drawing the seed's own frame from the next parameter change on.
  @Test
  fun `keeps an image clip's still across a parameter swap`() =
    runTest {
      val clips = listOf(imageClip(PHOTO))
      val composition = resolved(clips, PHOTO)

      composition.chain?.updateParameters(resolvedComposition(clips, PHOTO))

      composition.spans.single().still shouldBe MediaSource.Image(PHOTO_IMAGE, PHOTO)
    }

  // A crop or a scale changing a clip's fit moves nothing on the timeline, so a swap has to carry the clip's new
  // placement across rather than keep drawing at the old one.
  @Test
  fun `takes each clip's new placement across a parameter swap`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val crop = Crop(AspectRatio(4, 5), Fit.Contain)
      val placement = placementOf(Size(640, 360), listOf(listOf(crop, KenBurns(PAN_FROM, NormalizedRect.Full))), OUTPUT)
      val composition = resolved(listOf(clip(first, Size(640, 360), Duration.ZERO, 1.seconds)), 1.seconds)

      composition.chain?.updateParameters(
        resolvedComposition(
          listOf(
            clip(
              first,
              Size(640, 360),
              Duration.ZERO,
              1.seconds,
              placement = placement,
              canvasEffectIndices = listOf(0),
            ),
          ),
          1.seconds,
        ),
      )

      val span = composition.spans.single()
      span.placement shouldBeSameInstanceAs placement
      span.drawnRect shouldBe placement.drawnRect
    }

  private companion object {
    // A track offset that divides neither the pass length nor the run, so a span counted from the
    // wrong place lands somewhere the tiling assertion can see.
    val BED_START = 700.milliseconds

    // How far the composition runs past the track's own laid run, which is the room a pass laid
    // whole and only then measured would have overrun into.
    val BEYOND_THE_RUN = 900.milliseconds
  }
}
