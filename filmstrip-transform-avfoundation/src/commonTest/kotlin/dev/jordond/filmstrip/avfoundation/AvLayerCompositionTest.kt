package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.avfoundation.internal.composition.AvCompositorInstruction
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.export.AvDriver
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.chainedProber
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.transform.internal.negotiation.LAYER_LOOPING_PENDING
import dev.jordond.filmstrip.transform.internal.negotiation.LAYER_TRANSITIONS_PENDING
import dev.jordond.filmstrip.transform.internal.negotiation.LayerAsk
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSNumber
import kotlin.test.Test
import kotlin.time.Duration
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

  @Test
  fun `a translucent still layer lays a track of its own and is held as a still`() =
    runTest {
      val duration = LAYER_LENGTH.milliseconds
      val still =
        ResolvedClip(
          source = MediaSource.Image(PHOTO_IMAGE, duration),
          info = imageMediaInfoOf(Size(640, 360), EXIF_ORIENTATION_NORMAL, "png", duration, hasAlpha = true),
          start = Duration.ZERO,
          end = duration,
          effects = emptyList(),
          gain = ResolvedGain.constant(1f, Duration.ZERO, duration),
          startsAtKeyFrame = false,
          span = TimeRange.of(Duration.ZERO, duration),
          sourceIndex = 0,
          lane = 0,
        ).rolled(Rolled(LAYER_LENGTH, LAYER_AT, 0))
      val track =
        ResolvedTrack(
          TrackContent.Video,
          looping = false,
          start = LAYER_AT.milliseconds,
          clips = listOf(still),
          layer = ResolvedLayer(NormalizedRect(0.5f, 0f, 1f, 0.5f), 0.5f),
        )

      val composition = overlapped(Rolled(1_000, 0, 0), layer = track).toAvComposition()
      val (primary, layer) = composition.spans.partition { it.layer == null }

      layer.single().track shouldBe 1
      primary.single().track shouldBe 0
      layer.single().hasAlpha shouldBe true
      layer.single().still shouldBe MediaSource.Image(PHOTO_IMAGE, duration)
      composition.drawnByCompositor shouldBe true
    }

  @Test
  fun `a looping or transitioned layer is refused with the shared reason`() {
    val driver = AvDriver(chainedProber(ComponentRegistry.Builder().build()), ComponentRegistry.Builder().build())

    driver.layerLimit(LayerAsk(hdrTransfer = null, transitions = false, looping = true)) shouldBe LAYER_LOOPING_PENDING
    driver.layerLimit(LayerAsk(hdrTransfer = null, transitions = true, looping = false)) shouldBe
      LAYER_TRANSITIONS_PENDING
    driver.layerLimit(LayerAsk(hdrTransfer = null, transitions = false, looping = false)) shouldBe null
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
