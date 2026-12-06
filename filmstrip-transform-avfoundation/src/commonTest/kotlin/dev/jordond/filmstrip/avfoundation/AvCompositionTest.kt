package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.AvCompositorInstruction
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetTrackSegment
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_709_2
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_709_2
import platform.AVFoundation.segments
import platform.AVFoundation.tracksWithMediaType
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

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

  @Test
  fun `gives an image clip a real slot on the timeline`() =
    runTest {
      val composition = resolved(listOf(imageClip(PHOTO)), PHOTO)

      composition.composition.duration.toDuration() shouldBe PHOTO
      composition.spans.single().still shouldBe MediaSource.Image(PHOTO_IMAGE, PHOTO)
      composition.spans.single().start shouldBe Duration.ZERO
    }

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

  @Test
  fun `keeps an image clip's still across a parameter swap`() =
    runTest {
      val clips = listOf(imageClip(PHOTO))
      val composition = resolved(clips, PHOTO)

      composition.chain?.updateParameters(resolvedComposition(clips, PHOTO))

      composition.spans.single().still shouldBe MediaSource.Image(PHOTO_IMAGE, PHOTO)
    }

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

  @Test
  fun `lays one video track for clips that do not overlap`() =
    runTest {
      val composition = threeClips()

      composition.composition.tracksWithMediaType(AVMediaTypeVideo).size shouldBe 1
    }

  @Test
  fun `keeps both overlapping videos whole on a track each`() =
    runTest {
      val composition = overlapped(Rolled(1_000, 0, 0), Rolled(1_000, 600, 1)).toAvComposition()

      composition.litRanges() shouldBe
        listOf(listOf(0.laid() to 1_000.laid()), listOf(600.laid() to 1_600.laid()))
      composition.spans.map { it.start to it.end } shouldBe
        listOf(0.laid() to 1_000.laid(), 600.laid() to 1_600.laid())
    }

  @Test
  fun `names both tracks in the compositor's instruction`() =
    runTest {
      val composition = overlapped(Rolled(1_000, 0, 0), Rolled(1_000, 600, 1)).toAvComposition()

      val ids = composition.videoTracks().map { it.trackID }
      val instruction = composition.videoComposition?.instructions?.single() as AvCompositorInstruction

      composition.drawnByCompositor shouldBe true
      ids.size shouldBe 2
      instruction.requiredSourceTrackIDs().map { (it as NSNumber).intValue } shouldBe ids
    }

  @Test
  fun `draws through the compositor only once two bt709 videos overlap`() =
    runTest {
      val tagged = taggedClip()
      val apart = overlapped(Rolled(1_000, 0, 0), Rolled(1_000, 1_000, 0), path = tagged).toAvComposition()
      val overlapping = overlapped(Rolled(1_000, 0, 0), Rolled(1_000, 600, 1), path = tagged).toAvComposition()

      apart.spans.all { it.sdColor == null } shouldBe true
      apart.drawnByCompositor shouldBe false
      overlapping.drawnByCompositor shouldBe true
    }

  @Test
  fun `lays three clips with two overlaps on two tracks`() =
    runTest {
      val composition =
        overlapped(Rolled(1_000, 0, 0), Rolled(1_000, 600, 1), Rolled(1_000, 1_200, 0)).toAvComposition()

      composition.litRanges() shouldBe
        listOf(
          listOf(0.laid() to 1_000.laid(), 1_200.laid() to 2_200.laid()),
          listOf(600.laid() to 1_600.laid()),
        )
    }

  @Test
  fun `cuts a still at the video it overlaps beside a video to video overlap`() =
    runTest {
      val photo = imageClip(1_000.milliseconds)
      val composition =
        overlapped(
          Rolled(1_000, 0, 0),
          Rolled(1_000, 600, 1),
          Rolled(1_000, 1_400, 0, still = photo),
          Rolled(1_000, 2_200, 1),
        ).toAvComposition()

      composition.litRanges() shouldBe
        listOf(
          listOf(0.laid() to 1_000.laid(), 1_600.laid() to 2_200.laid()),
          listOf(600.laid() to 1_600.laid(), 2_200.laid() to 3_200.laid()),
        )
      composition.spans.map { it.still != null } shouldBe listOf(false, false, true, false)
    }

  @Test
  fun `lays the passes of a looping track on two tracks and holds the last one`() =
    runTest {
      val resolved =
        overlapped(
          Rolled(1_000, 0, 0),
          Rolled(1_000, 800, 1),
          Rolled(1_000, 1_600, 0),
          looping = true,
          duration = 3_000.milliseconds,
        )
      val composition = resolved.toAvComposition()

      composition.litRanges() shouldBe
        listOf(
          listOf(0.laid() to 1_000.laid(), 1_600.laid() to 3_000.laid()),
          listOf(800.laid() to 1_800.laid()),
        )
      composition.spans.last().heldFrom shouldBe
        outputSlotTime(resolved.heldTail.first - 1, FrameRate.of(FRAME_RATE))
    }

  @Test
  fun `keeps the whole of a last clip that is dissolved into and fades out`() =
    runTest {
      val rate = FrameRate.of(FRAME_RATE)
      val into = TimeRange.of(600.milliseconds, 1_000.milliseconds)
      val out = TimeRange.of(1_400.milliseconds, 1_600.milliseconds)
      val composition =
        overlapped(
          Rolled(1_000, 0, 0),
          Rolled(
            1_000,
            600,
            1,
            transitionIn = dissolve(into, rate, TransitionPartner.Clip(0)),
            transitionOut = dissolve(out, rate, TransitionPartner.Colour(ArgbColor.Black)),
          ),
        ).toAvComposition()

      composition.litRanges() shouldBe
        listOf(listOf(0.laid() to 1_000.laid()), listOf(600.laid() to 1_600.laid()))
      composition.spans.last().end shouldBe 1_600.laid()
      composition.spans
        .last()
        .transitionOut
        ?.window shouldBe out
      composition.composition.duration.toDuration() shouldBe 1_600.laid()
    }

  private class Rolled(
    val length: Int,
    val at: Int,
    val lane: Int,
    val still: ResolvedClip? = null,
    val transitionIn: ResolvedTransition? = null,
    val transitionOut: ResolvedTransition? = null,
  )

  private fun overlapped(
    vararg rolled: Rolled,
    looping: Boolean = false,
    duration: Duration? = null,
    path: String = fixture("apple_export_a.mp4"),
  ): ResolvedComposition {
    val first = path
    val clips =
      rolled.map { it ->
        val base = it.still ?: clip(first, Size(640, 360), Duration.ZERO, it.length.milliseconds)
        base.rolled(it)
      }
    val end = clips.maxOf { it.span.end() }
    val base = resolvedComposition(clips.take(1), end)
    return ResolvedComposition(
      tracks =
        listOf(ResolvedTrack(TrackContent.AudioAndVideo, looping = looping, start = Duration.ZERO, clips = clips)),
      compositionEffects = base.compositionEffects,
      output = base.output,
      layoutSize = base.layoutSize,
      fill = base.fill,
      duration = duration ?: end,
      hdr = base.hdr,
      hdrTransfer = base.hdrTransfer,
      path = base.path,
      audio = base.audio,
      adjustments = base.adjustments,
    )
  }

  private fun ResolvedClip.rolled(rolled: Rolled): ResolvedClip =
    ResolvedClip(
      source = source,
      info = info,
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = TimeRange.of(rolled.at.milliseconds, rolled.at.milliseconds + sourceDuration),
      sourceIndex = sourceIndex,
      lane = rolled.lane,
      placement = placement,
      canvasEffectIndices = canvasEffectIndices,
      speed = speed,
      audioTrack = audioTrack,
      transitionIn = rolled.transitionIn,
      transitionOut = rolled.transitionOut,
    )

  @OptIn(ExperimentalFilmstripApi::class)
  private fun dissolve(
    window: TimeRange,
    frameRate: FrameRate,
    partner: TransitionPartner,
  ): ResolvedTransition =
    ResolvedTransition(TransitionKind.Dissolve, window, outputSlotsOf(window, frameRate), Easing.Linear, partner)

  private suspend fun taggedClip(): String {
    val path = TestScratch.directory + "filmstrip-av-composition-bt709.mp4"
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
      withContext(Dispatchers.Default) {
        writeTaggedBars(
          path,
          TAGGED_FRAMES,
          AVVideoColorPrimaries_ITU_R_709_2.orEmpty(),
          AVVideoYCbCrMatrix_ITU_R_709_2.orEmpty(),
        )
      }
    }
    return path
  }

  private fun Int.laid(): Duration = milliseconds.asLaid()

  private fun AvComposition.videoTracks(): List<AVAssetTrack> =
    composition.tracksWithMediaType(AVMediaTypeVideo).filterIsInstance<AVAssetTrack>()

  private fun AvComposition.litRanges(): List<List<Pair<Duration, Duration>>> =
    videoTracks().map { track ->
      val lit = ArrayList<Pair<Duration, Duration>>()
      track.segments.filterIsInstance<AVAssetTrackSegment>().filter { !it.empty }.forEach { segment ->
        val (start, end) =
          segment.timeMapping.useContents {
            target.start.readValue().toDuration() to CMTimeRangeGetEnd(target.readValue()).toDuration()
          }
        val last = lit.lastOrNull()
        if (last != null && last.second == start) lit[lit.lastIndex] = last.first to end else lit += start to end
      }
      lit
    }

  private companion object {
    val BED_START = 700.milliseconds

    const val TAGGED_FRAMES = 60

    val BEYOND_THE_RUN = 900.milliseconds
  }
}
