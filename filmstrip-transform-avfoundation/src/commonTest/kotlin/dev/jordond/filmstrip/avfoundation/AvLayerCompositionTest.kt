package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.AvCompositorInstruction
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSNumber
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalForeignApi::class)
class AvLayerCompositionTest : AvOverlapCase() {
  @Test
  fun `lays a layer on a composition track of its own and draws it through the compositor`() =
    runTest {
      val composition = overlapped(Rolled(1_000, 0, 0), layer = layerTrack()).toAvComposition()

      val ids = composition.videoTracks().map { it.trackID }
      val instruction = composition.videoComposition?.instructions?.single() as AvCompositorInstruction
      val (primary, layer) = composition.spans.partition { it.layer == null }

      composition.drawnByCompositor shouldBe true
      ids.size shouldBe 2
      instruction.requiredSourceTrackIDs().map { (it as NSNumber).intValue } shouldBe ids
      instruction.trackOf(primary.single()) shouldBe ids[0]
      instruction.trackOf(layer.single()) shouldBe ids[1]
      layer.single().track shouldBe 1
      layer.single().start to layer.single().end shouldBe (LAYER_AT.laid() to (LAYER_AT + LAYER_LENGTH).laid())
    }

  @Test
  fun `gives a layer a track id apart from the primary's second lane`() =
    runTest {
      val composition =
        overlapped(Rolled(1_000, 0, 0), Rolled(1_000, 600, 1), layer = layerTrack()).toAvComposition()

      val ids = composition.videoTracks().map { it.trackID }
      val instruction = composition.videoComposition?.instructions?.single() as AvCompositorInstruction
      val drawnFrom = composition.spans.map { instruction.trackOf(it) }

      ids.size shouldBe 3
      instruction.requiredSourceTrackIDs().map { (it as NSNumber).intValue } shouldBe ids
      drawnFrom shouldBe ids
    }

  @Test
  fun `runs the primary's last span to the end and stops a layer's span at its clip`() =
    runTest {
      val composition =
        overlapped(Rolled(400, 0, 0), layer = layerTrack(), duration = 1_000.milliseconds)
          .toAvComposition()

      val (primary, layer) = composition.spans.partition { it.layer == null }

      primary.single().end shouldBe composition.composition.duration.toDuration()
      layer.single().end shouldBe (LAYER_AT + LAYER_LENGTH).laid()
    }

  @Test
  fun `draws no layer over a clip whose source has no picture`() =
    runTest {
      val pictured = layerTrack()
      val silent = pictured.clips.single().withoutPicture(LAYER_AT + LAYER_LENGTH)
      val track =
        ResolvedTrack(
          TrackContent.Video,
          looping = false,
          start = pictured.start,
          clips = pictured.clips + silent,
          layer = pictured.layer,
        )
      val composition = overlapped(Rolled(1_000, 0, 0), layer = track).toAvComposition()

      val layer = composition.spans.filter { it.layer != null }

      layer.single().start to layer.single().end shouldBe (LAYER_AT.laid() to (LAYER_AT + LAYER_LENGTH).laid())
    }

  private fun ResolvedClip.withoutPicture(at: Int): ResolvedClip =
    ResolvedClip(
      source = source,
      info =
        MediaInfo(duration = info.duration, video = null, audioTracks = info.audioTracks, isExportable = true),
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = TimeRange.of(at.milliseconds, at.milliseconds + sourceDuration),
      sourceIndex = sourceIndex,
      lane = lane,
      placement = placement,
      canvasEffectIndices = canvasEffectIndices,
      speed = speed,
      audioTrack = audioTrack,
      transitionIn = null,
      transitionOut = null,
    )

  @Test
  fun `takes a layer's new rect and opacity across a swap`() =
    runTest {
      val composition = overlapped(Rolled(1_000, 0, 0), layer = layerTrack()).toAvComposition()
      val moved = ResolvedLayer(NormalizedRect(0.1f, 0.2f, 0.6f, 0.7f), 0.75f)
      val swapped = overlapped(Rolled(1_000, 0, 0), layer = layerTrack(moved))

      composition.takesParametersOf(swapped) shouldBe true
      composition.updateParameters(swapped)

      val (primary, layer) = composition.spans.partition { it.layer == null }
      layer.single().layer shouldBe moved
      layer.single().track shouldBe 1
      layer.single().start to layer.single().end shouldBe (LAYER_AT.laid() to (LAYER_AT + LAYER_LENGTH).laid())
      primary.single().track shouldBe 0
    }

  @Test
  fun `refuses a swap that moves a layer or changes how many there are`() =
    runTest {
      val composition = overlapped(Rolled(1_000, 0, 0), layer = layerTrack()).toAvComposition()

      composition.takesParametersOf(overlapped(Rolled(1_000, 0, 0), layer = layerTrack(at = LAYER_AT + 100))) shouldBe
        false
      composition.takesParametersOf(overlapped(Rolled(1_000, 0, 0))) shouldBe false
      overlapped(Rolled(1_000, 0, 0)).toAvComposition().takesParametersOf(
        overlapped(Rolled(1_000, 0, 0), layer = layerTrack()),
      ) shouldBe false
    }
}
