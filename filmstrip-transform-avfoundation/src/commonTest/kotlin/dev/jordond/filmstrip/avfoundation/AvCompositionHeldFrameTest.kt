package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TICK
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.segments
import platform.AVFoundation.timeRange
import platform.AVFoundation.tracksWithMediaType
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.Foundation.NSURL
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The frames the lowering holds: a clip that runs past its source's picture, and the tail a primary holds
 * under something longer.
 */
@OptIn(ExperimentalForeignApi::class)
class AvCompositionHeldFrameTest : AvCompositionCase() {
  // The first clip reads 30 ms past the two seconds of picture its source holds, and its slots reach 10 ms further.
  // The last opens a single tick before the picture ends. Neither reads past the picture, and each holds a read inside
  // its last frame over the rest of its slots. The middle clip ends well inside its picture and is laid as it reads,
  // one segment playing as long as it fills.
  @Test
  fun `stretches the last frame only for a clip that runs past its source's picture`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val picture = videoEndOf(first)
      val lastTick = picture - MEDIA_TICK
      val lastFrame = frameTimeOf(SOURCE_FRAMES.toLong() - 1, FrameRate.of(FRAME_RATE))
      val resolved =
        resolvedComposition(
          clips =
            listOf(
              clip(first, Size(640, 360), Duration.ZERO, OUTLASTING, mediaDuration = OUTLASTING),
              clip(first, Size(640, 360), Duration.ZERO, 1.seconds),
              clip(first, Size(640, 360), lastTick, lastTick + 1.seconds),
            ),
          duration = OUTLASTING + 2.seconds,
          frameRate = FrameRate.of(GRID_RATE),
        )
      val laid = resolved.tracks.single().clips

      val video = resolved.toAvComposition().segmentsOf(AVMediaTypeVideo)

      val (overrunning, fitting, lastTickOnly) =
        laid.map { clip ->
          val opens = gridTime(clip.span.start, FrameRate.of(GRID_RATE)).asLaid()
          val closes = gridTime(clip.span.end(), FrameRate.of(GRID_RATE)).asLaid()
          video.filter { it.start >= opens && it.start < closes } to closes
        }
      listOf(overrunning, lastTickOnly).forEach { (segments, closes) ->
        segments.none { it.empty } shouldBe true
        segments.last().end shouldBe closes
        segments.forEach { segment ->
          withClue("a segment reads to ${segment.sourceEnd}, past the $picture picture") {
            (segment.sourceEnd <= picture).shouldBeTrue()
          }
        }
        val held = segments.last()
        withClue("the held segment reads from ${held.sourceStart}, before the last frame at $lastFrame") {
          (held.sourceStart >= lastFrame.asLaid()).shouldBeTrue()
        }
      }
      val plain = fitting.first.single()
      (plain.sourceEnd - plain.sourceStart) shouldBe (plain.end - plain.start)
    }

  // The primary is cut from 300 ms to 1.3 s of a two second source, so reading on past its last slot would play frames
  // the edit cut away. At 25 fps from a 30 fps source the last slot shows the frame nearest its own time rather than
  // the one just before the cut, and that is the frame held.
  @Test
  fun `runs the primary's last clip to the end of the held tail on its last slot's frame`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val bed = fixture("apple_export_long.mp4")
      val resolved = underBed(clip(first, Size(640, 360), TRIM_FROM, TRIM_FROM + 1.seconds), bed, BED_RUN)
      val primary =
        resolved.tracks
          .first()
          .clips
          .single()
      val tail = resolved.heldTail
      tail.isEmpty() shouldBe false
      val lastCovered = outputSlotTime(tail.first - 1, FrameRate.of(GRID_RATE))
      val frames = (0..SOURCE_FRAMES).map { frameTimeOf(it.toLong(), FrameRate.of(FRAME_RATE)) }
      val target =
        sourceTimeOfSlot(
          primary.start,
          primary.span.start,
          primary.speed,
          tail.first - 1,
          FrameRate.of(GRID_RATE),
          primary.runStart,
        )
      val heldFrame = frames[checkNotNull(nearestSourceFrame(frames, target))]

      val composition = resolved.toAvComposition()

      val video = composition.segmentsOf(AVMediaTypeVideo)
      video.last().end shouldBe outputSlotTime(tail.last + 1, FrameRate.of(GRID_RATE)).asLaid()
      video.forEach { segment ->
        withClue("a segment opens at ${segment.sourceStart}, past the $heldFrame frame the last slot shows") {
          (segment.sourceStart <= heldFrame.asLaid()).shouldBeTrue()
        }
      }
      val held = video.last()
      withClue("the held frame's segment opens at ${held.start}") {
        (
          held.start in lastCovered.asLaid()..outputSlotTime(
            tail.first,
            FrameRate.of(GRID_RATE),
          ).asLaid()
        ).shouldBeTrue()
      }
      held.sourceStart shouldBe heldFrame.asLaid()
      held.sourceEnd shouldBe (held.sourceStart + MEDIA_TICK).asLaid()
      composition.spans.last().heldFrom shouldBe lastCovered
      withClue("the last span ends short of the bed") {
        (composition.spans.last().end >= resolved.duration).shouldBeTrue()
      }

      composition.chain?.updateParameters(resolved)
      composition.spans.last().heldFrom shouldBe lastCovered
    }

  // The primary's own cut outlasts its source's picture by 30 ms, same as apple_export_a.mp4 does in the
  // picture-overrun test, and it sits under a bed that outlasts it by seconds more. The slots past the picture show its
  // last frame, and the held tail keeps that frame on screen out to the bed's own end.
  @Test
  fun `combines the in-clip hold with the held tail when the primary's last clip outruns its own picture`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val bed = fixture("apple_export_long.mp4")
      val picture = videoEndOf(first)
      val resolved =
        underBed(clip(first, Size(640, 360), Duration.ZERO, OUTLASTING, mediaDuration = OUTLASTING), bed, BED_RUN)
      val tail = resolved.heldTail
      tail.isEmpty() shouldBe false

      val composition = resolved.toAvComposition()

      val held = composition.segmentsOf(AVMediaTypeVideo).last()
      held.sourceStart shouldBe frameTimeOf(SOURCE_FRAMES.toLong() - 1, FrameRate.of(FRAME_RATE)).asLaid()
      withClue("the last frame is read past the $picture picture") { (held.sourceEnd <= picture).shouldBeTrue() }
      held.end shouldBe outputSlotTime(tail.last + 1, FrameRate.of(GRID_RATE)).asLaid()
      composition.spans.last().heldFrom shouldBe outputSlotTime(tail.first - 1, FrameRate.of(GRID_RATE))
    }

  // Under a longer bed the plan draws on the grid, and at the source's own rate each slot's nearest frame is the one a
  // plain read reaches, so the clip stays one segment as it plays and one more holds its last frame.
  @Test
  fun `plays a clip whose frames land on its slots as one segment under a held tail`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val bed = fixture("apple_export_long.mp4")
      val resolved =
        underBed(clip(first, Size(640, 360), TRIM_FROM, TRIM_FROM + 1.seconds), bed, BED_RUN, FrameRate.of(FRAME_RATE))
      resolved.heldTail.isEmpty() shouldBe false

      val video = resolved.toAvComposition().segmentsOf(AVMediaTypeVideo)

      video.size shouldBe 2
      val played = video.first()
      played.start shouldBe Duration.ZERO
      (played.sourceEnd - played.sourceStart) shouldBe (played.end - played.start)
      played.sourceStart shouldBe TRIM_FROM.asLaid()
      video.last().sourceEnd shouldBe (video.last().sourceStart + MEDIA_TICK).asLaid()
    }

  // A still is drawn from its image on every slot, so its tail only needs the segments to reach the end.
  @Test
  fun `runs a still primary to the end of the held tail`() =
    runTest {
      val bed = fixture("apple_export_long.mp4")
      val resolved = underBed(imageClip(1.seconds), bed, BED_RUN)
      val tail = resolved.heldTail

      val composition = resolved.toAvComposition()

      val video = composition.segmentsOf(AVMediaTypeVideo)
      video.last().end shouldBe outputSlotTime(tail.last + 1, FrameRate.of(GRID_RATE)).asLaid()
      video.none { it.empty } shouldBe true
      composition.spans.single().heldFrom shouldBe outputSlotTime(tail.first - 1, FrameRate.of(GRID_RATE))
    }

  // A trim from a third of a frame to most of one, moved onto later frames, so only the nearest frame's own time reads
  // back. Holding that one read stretched over the slot writes one frame with nothing after it.
  @Test
  fun `holds the frame nearest a trim that holds none across its slots`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val sourceFrame = 1.seconds / 30
      val trim = sourceFrame * 20 + 10.milliseconds to sourceFrame * 20 + 30.milliseconds
      val laid = clip(first, Size(640, 360), trim.first, trim.second)

      val video =
        resolvedComposition(listOf(laid), 20.milliseconds, frameRate = FrameRate.of(GRID_RATE))
          .toAvComposition()
          .segmentsOf(AVMediaTypeVideo)

      val held = video.single()
      held.start shouldBe Duration.ZERO
      held.end shouldBe
        outputSlotTime(outputSlotsOf(laid.span, FrameRate.of(GRID_RATE)).last + 1, FrameRate.of(GRID_RATE)).asLaid()
      withClue("the read opens at ${held.sourceStart}, not inside frame 20") {
        (held.sourceStart in (sourceFrame * 20)..(sourceFrame * 21)).shouldBeTrue()
        (held.sourceEnd - held.sourceStart < sourceFrame).shouldBeTrue()
      }
    }

  @Test
  fun `holds no frame when nothing outlasts the primary`() =
    runTest {
      val resolved = threeClipsResolved()
      resolved.heldTail.isEmpty() shouldBe true

      resolved.toAvComposition().spans.forEach { it.heldFrom shouldBe null }
    }

  /**
   * [primary] alone on the first track at [frameRate], under an audio track reading [run] of [bed], so the
   * composition runs as long as the bed does.
   */
  private fun underBed(
    primary: ResolvedClip,
    bed: String,
    run: Duration,
    frameRate: FrameRate = FrameRate.of(GRID_RATE),
  ): ResolvedComposition {
    val single = resolvedComposition(listOf(primary), primary.outputDuration, frameRate)
    val audio =
      ResolvedTrack(
        content = TrackContent.Audio,
        looping = false,
        start = Duration.ZERO,
        clips = laidFrom(Duration.ZERO, listOf(clip(bed, Size(1280, 720), Duration.ZERO, run))),
      )
    return ResolvedComposition(
      tracks = single.tracks + audio,
      compositionEffects = single.compositionEffects,
      output = single.output,
      layoutSize = single.layoutSize,
      fill = single.fill,
      duration = run,
      hdr = single.hdr,
      hdrTransfer = single.hdrTransfer,
      audio = single.audio,
      adjustments = single.adjustments,
      path = single.path,
    )
  }

  /**
   * Where the picture in the file at [path] ends, read off its video track rather than the asset's duration.
   */
  private fun videoEndOf(path: String): Duration {
    val track =
      AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
        .tracksWithMediaType(AVMediaTypeVideo)
        .single() as AVAssetTrack
    return CMTimeRangeGetEnd(track.timeRange).toDuration()
  }

  private companion object {
    // How many frames apple_export_a.mp4 holds at that rate.
    const val SOURCE_FRAMES = 60

    // Where a primary cut out of the middle of its source opens, and how long the bed under it runs.
    val TRIM_FROM = 300.milliseconds
    val BED_RUN = 5.seconds
  }
}
