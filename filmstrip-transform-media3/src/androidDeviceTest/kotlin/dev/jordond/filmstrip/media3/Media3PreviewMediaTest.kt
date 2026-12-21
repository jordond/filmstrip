package dev.jordond.filmstrip.media3

import androidx.media3.common.Effect
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbMatrix
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.preview.Media3Preview
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.toMedia3PreviewOnDeviceRoute
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class Media3PreviewMediaTest {
  @Test
  fun spansTileTheTimelineBehindTheGapTheTrackStartsWith() {
    val preview =
      composition(
        trackStart = 500.milliseconds,
        clips = laid(500.milliseconds, "a.mp4" to 1.seconds, "b.mp4" to 2.seconds),
      ).toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    preview.spans.map { it.start } shouldBe listOf(500.milliseconds, 1_500.milliseconds)
    preview.spans.map { it.end } shouldBe listOf(1_500.milliseconds, 3_500.milliseconds)
  }

  @Test
  fun aCompositionTimeMapsToAPositionInsideTheClipCoveringIt() {
    val preview =
      composition(
        trackStart = 500.milliseconds,
        clips = laid(500.milliseconds, "a.mp4" to 1.seconds, "b.mp4" to 2.seconds),
      ).toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    val first = checkNotNull(preview.spanAt(900.milliseconds))
    first.positionIn(900.milliseconds) shouldBe 400.milliseconds

    val second = checkNotNull(preview.spanAt(2_300.milliseconds))
    second.positionIn(2_300.milliseconds) shouldBe 800.milliseconds
  }

  @Test
  fun spansOpenOnTheSlotsAnOffGridTrackStartLandsOn() {
    val clips = laid(HALF_SLOT_IN, "a.mp4" to 1.seconds, "b.mp4" to 2.seconds)
    val preview =
      composition(trackStart = HALF_SLOT_IN, clips = clips, frameRate = FrameRate.of(OFF_GRID_RATE))
        .toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    preview.spans.map { it.start } shouldBe
      clips.map {
        outputSlotTime(
          outputSlotsOf(it.span, FrameRate.of(OFF_GRID_RATE)).first,
          FrameRate.of(OFF_GRID_RATE),
        )
      }
    preview.spans.map { it.end } shouldBe
      clips.map {
        outputSlotTime(
          outputSlotsOf(it.span, FrameRate.of(OFF_GRID_RATE)).last + 1,
          FrameRate.of(OFF_GRID_RATE),
        )
      }
  }

  @Test
  fun aCompositionTimeMapsFromTheSlotItsClipOpensOn() {
    val clips = laid(HALF_SLOT_IN, "a.mp4" to 1.seconds, "b.mp4" to 2.seconds)
    val preview =
      composition(trackStart = HALF_SLOT_IN, clips = clips, frameRate = FrameRate.of(OFF_GRID_RATE))
        .toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    val first = checkNotNull(preview.spanAt(900.milliseconds))
    first.positionIn(900.milliseconds) shouldBe 900.milliseconds - outputSlotTime(1, FrameRate.of(OFF_GRID_RATE))

    val second = checkNotNull(preview.spanAt(2_300.milliseconds))
    val secondOpens =
      outputSlotTime(outputSlotsOf(clips[1].span, FrameRate.of(OFF_GRID_RATE)).first, FrameRate.of(OFF_GRID_RATE))
    second.positionIn(2_300.milliseconds) shouldBe 2_300.milliseconds - secondOpens
  }

  @Test
  fun theGapTheTrackStartsWithCoversNoClipAtAll() {
    val preview =
      composition(trackStart = 500.milliseconds, clips = laid(500.milliseconds, "a.mp4" to 1.seconds))
        .toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    preview.spanAt(200.milliseconds) shouldBe null
  }

  @Test
  fun aColorParameterReachesTheStandingChainWithoutItBeingRebuilt() {
    Media3Route.entries.forEach { route ->
      val preview =
        composition(compositionEffects = listOf(brightness(DIM))).toMedia3Preview(Media3ClipReads.None, route)
      val live = preview.liveMatrix()
      live.gain() shouldBe (DIM plusOrMinus TOLERANCE)

      preview.updateParameters(
        composition(compositionEffects = listOf(brightness(BRIGHT))),
        Media3ClipReads.None,
      ) shouldBe
        true

      live.gain() shouldBe (BRIGHT plusOrMinus TOLERANCE)
      preview.liveMatrix() shouldBe live
    }
  }

  @Test
  fun aMatrixThatWouldStillBeANoOpKeepsItsPositionInTheChain() {
    Media3Route.entries.forEach { route ->
      val preview =
        composition(
          compositionEffects = listOf(brightness(1f)),
        ).toMedia3Preview(Media3ClipReads.None, route)

      preview.liveMatrix().isNoOp(FRAME.width, FRAME.height) shouldBe false
    }
  }

  @Test
  fun anEffectAddedToTheChainIsRefusedSinceTheShapeMoved() {
    val preview =
      composition(
        compositionEffects = listOf(brightness(DIM)),
      ).toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    preview.updateParameters(
      composition(compositionEffects = listOf(brightness(DIM), brightness(BRIGHT))),
      Media3ClipReads.None,
    ) shouldBe
      false
  }

  @Test
  fun aFillColorIsRefusedSinceThePassThatPaintsItIsBuiltOnce() {
    Media3Route.entries.forEach { route ->
      val preview = composition(fill = Fill.Solid(RED), trackStart = LEAD).toMedia3Preview(Media3ClipReads.None, route)

      preview.updateParameters(composition(fill = Fill.Solid(RED), trackStart = LEAD), Media3ClipReads.None) shouldBe
        true
      preview.updateParameters(composition(fill = Fill.Solid(BLUE), trackStart = LEAD), Media3ClipReads.None) shouldBe
        false
    }
  }

  @Test
  fun anOutputFrameThatMovedIsRefusedWhateverTheChainLooksLike() {
    val preview = composition().toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    preview.updateParameters(composition(output = Size(160, 90)), Media3ClipReads.None) shouldBe false
  }

  @Test
  fun aPlannedBitrateIsNoReasonToRebuild() {
    val preview = composition().toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    preview.updateParameters(composition(bitrate = PLANNED_BITRATE), Media3ClipReads.None) shouldBe true
  }

  @Test
  fun droppingTheAudioIsRefused() {
    val preview = composition().toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    preview.updateParameters(composition(audioCodec = AudioCodec.None), Media3ClipReads.None) shouldBe false
  }

  @Test
  fun leavingTheCopyPathIsRefusedWithNoSlotOnEitherSide() {
    val preview = composition(path = ExportPath.Copy).toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    preview.updateParameters(composition(path = ExportPath.Transcode), Media3ClipReads.None) shouldBe false
  }

  @Test
  fun anEffectThatIsNeitherAColorNorAGeometryMatrixIsRefused() {
    val preview = composition(compositionEffects = listOf(opaque())).toMedia3PreviewOnDeviceRoute(Media3ClipReads.None)

    preview.updateParameters(composition(compositionEffects = listOf(opaque())), Media3ClipReads.None) shouldBe false
  }

  private fun Media3Preview.liveMatrix(): RgbMatrix =
    (
      composition.sequences.flatMap { sequence -> sequence.editedMediaItems.flatMap { it.effects.videoEffects } } +
        compositionEffects
    ).filterIsInstance<RgbMatrix>()
      .single()

  private fun RgbMatrix.gain(): Float = getMatrix(0L, false)[0]

  private fun brightness(scale: Float): ResolvedEffect =
    ResolvedEffect(
      EffectId("brightness"),
      PlatformEffect(
        RgbAdjustment
          .Builder()
          .setRedScale(scale)
          .setGreenScale(scale)
          .setBlueScale(scale)
          .build(),
      ),
      EffectStage.Color,
    )

  private fun opaque(): ResolvedEffect =
    ResolvedEffect(EffectId("opaque"), PlatformEffect(OpaqueEffect()), EffectStage.Color)

  private fun composition(
    output: Size = FRAME,
    fill: Fill = Fill.Black,
    trackStart: Duration = Duration.ZERO,
    compositionEffects: List<ResolvedEffect> = emptyList(),
    clips: List<ResolvedClip> = laid(Duration.ZERO, "a.mp4" to 1.seconds),
    frameRate: FrameRate = FrameRate.of(30),
    bitrate: Bitrate? = null,
    audioCodec: AudioCodec = AudioCodec.Aac,
    path: ExportPath = ExportPath.Transcode,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = TrackContent.AudioAndVideo,
            looping = false,
            start = trackStart,
            clips = clips,
            layer = null,
          ),
        ),
      compositionEffects = compositionEffects,
      output =
        OutputFormat(
          size = output,
          videoCodec = VideoCodec.H264,
          audioCodec = audioCodec,
          bitrate = bitrate,
          frameRate = frameRate,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = output,
      fill = fill,
      duration = trackStart + clips.fold(Duration.ZERO) { total, clip -> total + clip.sourceDuration },
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = path,
    )

  private fun laid(
    from: Duration,
    vararg clips: Pair<String, Duration>,
  ): List<ResolvedClip> {
    var at = from
    return clips.map { (source, length) -> clip(source, length, at).also { at += length } }
  }

  private fun clip(
    source: String,
    length: Duration,
    at: Duration,
    size: Size = FRAME,
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.ofPath(source),
      info =
        MediaInfo(
          duration = length,
          video =
            VideoTrackInfo(
              codedSize = size,
              displaySize = size,
              rotationDegrees = 0,
              pixelAspectRatio = 1f,
              frameRate = FrameRate.of(30),
              codec = trackCodecOf("avc1"),
              bitDepth = 8,
              colorSpace = ColorSpace.Bt709,
              hdrTransfer = null,
              bitrate = null,
              hasAlpha = false,
            ),
          audioTracks = emptyList(),
          isExportable = true,
        ),
      start = Duration.ZERO,
      end = length,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, length),
      startsAtKeyFrame = false,
      span = TimeRange.of(at, at + length),
      sourceIndex = 0,
      lane = 0,
    )

  private companion object {
    val FRAME = Size(320, 180)
    val LEAD = 500.milliseconds

    val HALF_SLOT_IN = 20.milliseconds
    const val OFF_GRID_RATE = 25
    val PLANNED_BITRATE = Bitrate.kbps(750)
    const val DIM = 0.4f
    const val BRIGHT = 1.4f
    const val TOLERANCE = 0.0001f
    val RED = ArgbColor(0xFFFF0000)
    val BLUE = ArgbColor(0xFF0000FF)
  }
}

private class OpaqueEffect : Effect
