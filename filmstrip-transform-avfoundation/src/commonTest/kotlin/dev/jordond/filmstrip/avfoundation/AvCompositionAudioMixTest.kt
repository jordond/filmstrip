package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetTrackSegment
import platform.AVFoundation.AVAudioMixInputParameters
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.segments
import platform.AVFoundation.tracksWithMediaType
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalForeignApi::class)
class AvCompositionAudioMixTest : AvCompositionCase() {
  @Test
  fun `builds no audio mix when every clip's curve is unity`() =
    runTest {
      val composition = threeClips()

      composition.audioMix shouldBe null
    }

  @Test
  fun `writes a flat gain below unity as a ramp across the placement`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val gain = ResolvedGain.constant(0.5f, Duration.ZERO, 500.milliseconds)

      val composition =
        resolved(listOf(clip(first, Size(640, 360), Duration.ZERO, 500.milliseconds, gain)), 500.milliseconds)

      val ramp = composition.soleAudioParameters()?.rampAt(Duration.ZERO) ?: error("expected a volume at time zero")
      ramp.start shouldBe 0.5f
      ramp.end shouldBe 0.5f
      ramp.rangeStart shouldBe Duration.ZERO
      ramp.rangeLength shouldBe 500.milliseconds
    }

  @Test
  fun `holds each constant clip's own level across its own span`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val second = fixture("apple_export_b.mp4")
      val clips =
        listOf(
          clip(first, Size(640, 360), Duration.ZERO, LEADING),
          clip(
            second,
            Size(480, 270),
            Duration.ZERO,
            TRAILING,
            ResolvedGain.constant(0.4f, Duration.ZERO, TRAILING),
          ),
        )
      val leading = clips[0].gain.constant ?: error("the leading clip should carry a constant")
      val trailing = clips[1].gain.constant ?: error("the trailing clip should carry a constant")

      val composition = resolved(clips, LEADING + TRAILING)
      val parameters = composition.soleAudioParameters() ?: error("expected an audio mix")

      listOf(Duration.ZERO, 300.milliseconds, 500.milliseconds).forEach { at ->
        val ramp = parameters.rampAt(at) ?: error("expected a ramp at $at")
        ramp.start shouldBe leading
        ramp.end shouldBe leading
        ramp.rangeStart shouldBe Duration.ZERO
        ramp.rangeLength shouldBe LEADING
      }

      listOf(LEADING, 1_000.milliseconds, 1_400.milliseconds).forEach { at ->
        val ramp = parameters.rampAt(at) ?: error("expected a ramp at $at")
        ramp.start shouldBe trailing
        ramp.end shouldBe trailing
        ramp.rangeStart shouldBe LEADING
        ramp.rangeLength shouldBe TRAILING
      }
    }

  @Test
  fun `ramps a clip's gain across the audio mix at the breakpoints its own curve holds`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val second = fixture("apple_export_b.mp4")
      val ramp =
        ResolvedGain(
          listOf(
            GainSegment(Duration.ZERO, 400.milliseconds, 0.2f, 0.8f),
            GainSegment(400.milliseconds, 1_000.milliseconds, 0.8f, 0.3f),
          ),
        )

      val composition =
        resolved(
          listOf(
            clip(first, Size(640, 360), Duration.ZERO, 300.milliseconds),
            clip(second, Size(480, 270), Duration.ZERO, 1_000.milliseconds, ramp),
          ),
          1_300.milliseconds,
        )
      val parameters = composition.soleAudioParameters() ?: error("expected an audio mix")

      val firstLeg = parameters.rampAt(500.milliseconds) ?: error("expected a ramp at 500ms")
      firstLeg.start shouldBe 0.2f
      firstLeg.end shouldBe 0.8f
      firstLeg.rangeStart shouldBe 300.milliseconds
      firstLeg.rangeLength shouldBe 400.milliseconds

      val secondLeg = parameters.rampAt(1_000.milliseconds) ?: error("expected a ramp at 1000ms")
      secondLeg.start shouldBe 0.8f
      secondLeg.end shouldBe 0.3f
      secondLeg.rangeStart shouldBe 700.milliseconds
      secondLeg.rangeLength shouldBe 600.milliseconds
    }

  @Test
  fun `writes a zero-length segment as a step rather than a ramp`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val step =
        ResolvedGain(
          listOf(
            GainSegment(Duration.ZERO, 400.milliseconds, 1f, 1f),
            GainSegment(400.milliseconds, 400.milliseconds, 1f, 0f),
            GainSegment(400.milliseconds, 1_000.milliseconds, 0f, 0f),
          ),
        )

      val composition =
        resolved(listOf(clip(first, Size(640, 360), Duration.ZERO, 1_000.milliseconds, step)), 1_000.milliseconds)
      val parameters = composition.soleAudioParameters() ?: error("expected an audio mix")

      parameters.rampAt(200.milliseconds)?.start shouldBe 1f
      val afterStep = parameters.rampAt(700.milliseconds) ?: error("expected a volume after the step")
      afterStep.start shouldBe 0f
      afterStep.end shouldBe 0f
    }

  @Test
  fun `lays one audio track for a track whose clips do not overlap`() =
    runTest {
      val composition = threeClips()

      composition.composition.tracksWithMediaType(AVMediaTypeAudio).size shouldBe 1
    }

  @Test
  fun `lays two audio tracks for overlapping clips and ramps each clip on its own track`() =
    runTest {
      val composition = overlapped().toAvComposition()
      val parameters =
        composition.audioMix?.inputParameters?.filterIsInstance<AVAudioMixInputParameters>() ?: error("expected a mix")

      composition.composition.tracksWithMediaType(AVMediaTypeAudio).size shouldBe 2
      parameters.size shouldBe 2

      val outgoing = parameters[0].rampAt(800.milliseconds) ?: error("expected a ramp on the first lane")
      outgoing.start shouldBe 1f
      outgoing.end shouldBe LOW
      outgoing.rangeStart shouldBe 600.milliseconds
      outgoing.rangeLength shouldBe 400.milliseconds

      val incoming = parameters[1].rampAt(800.milliseconds) ?: error("expected a ramp on the second lane")
      incoming.start shouldBe LOW
      incoming.end shouldBe 1f
      incoming.rangeStart shouldBe 600.milliseconds
      incoming.rangeLength shouldBe 400.milliseconds
    }

  @Test
  fun `leaves each lane's track empty where the other lane's clip sounds`() =
    runTest {
      val composition = overlapped(thirdClip = true).toAvComposition()
      val tracks = composition.composition.tracksWithMediaType(AVMediaTypeAudio).filterIsInstance<AVAssetTrack>()

      tracks.size shouldBe 2
      tracks.map { track ->
        track.segments
          .filterIsInstance<AVAssetTrackSegment>()
          .filter { !it.empty }
          .size
      } shouldBe
        listOf(2, 1)
    }

  private fun overlapped(thirdClip: Boolean = false): ResolvedComposition {
    val first = fixture("apple_export_a.mp4")
    val second = fixture("apple_export_b.mp4")
    val size = Size(640, 360)
    val fall =
      ResolvedGain(
        listOf(
          GainSegment(Duration.ZERO, 600.milliseconds, 1f, 1f),
          GainSegment(600.milliseconds, 1_000.milliseconds, 1f, LOW),
        ),
      )
    val rise =
      ResolvedGain(
        listOf(
          GainSegment(Duration.ZERO, 400.milliseconds, LOW, 1f),
          GainSegment(400.milliseconds, 1_000.milliseconds, 1f, 1f),
        ),
      )
    val clips =
      listOfNotNull(
        clip(first, size, Duration.ZERO, 1_000.milliseconds, fall).placedAt(Duration.ZERO, lane = 0),
        clip(second, size, Duration.ZERO, 1_000.milliseconds, rise).placedAt(600.milliseconds, lane = 1),
        if (thirdClip) {
          clip(first, size, Duration.ZERO, 500.milliseconds).placedAt(1_700.milliseconds, lane = 0)
        } else {
          null
        },
      )
    val duration = clips.last().span.end()
    val base = resolvedComposition(clips.take(1), duration)
    return ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = TrackContent.AudioAndVideo,
            looping = false,
            start = Duration.ZERO,
            clips = clips,
            layer = null,
          ),
        ),
      compositionEffects = base.compositionEffects,
      output = base.output,
      layoutSize = base.layoutSize,
      fill = base.fill,
      duration = duration,
      hdr = base.hdr,
      hdrTransfer = base.hdrTransfer,
      path = base.path,
      audio = base.audio,
      adjustments = base.adjustments,
    )
  }

  private fun ResolvedClip.placedAt(
    at: Duration,
    lane: Int,
  ): ResolvedClip =
    ResolvedClip(
      source = source,
      info = info,
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = TimeRange.of(at, at + sourceDuration),
      sourceIndex = sourceIndex,
      lane = lane,
      placement = placement,
      canvasEffectIndices = canvasEffectIndices,
      speed = speed,
      audioTrack = audioTrack,
    )

  private companion object {
    const val LOW = 0.2f
    val LEADING = 600.milliseconds
    val TRAILING = 900.milliseconds
  }
}
