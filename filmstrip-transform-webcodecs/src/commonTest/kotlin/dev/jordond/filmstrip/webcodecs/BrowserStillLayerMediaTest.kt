@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.test.IccPictures
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerPlacementOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.resolve.layerSlotsOf
import dev.jordond.filmstrip.webcodecs.internal.BrowserPipeline
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.StillSamples
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.render.BrowserCompositor
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldNotBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class BrowserStillLayerMediaTest {
  private suspend fun primary(frames: Int = PRIMARY_FRAMES): MediaSource =
    MediaSource.ofBytes(makeClip(SIDE, SIDE, frames, RATE) { _, _ -> UNDER })

  private fun flat(
    rect: NormalizedRect,
    argb: Int = OVER_ARGB,
    hold: Duration = HOLD,
  ): MediaSource.Image {
    val pixels = pixelsOf(rect)
    return MediaSource.Image(ImageSource.ofBytes(OverlayPixels.pngOf(Size(pixels.width, pixels.height), argb)), hold)
  }

  private fun pixelsOf(rect: NormalizedRect): PixelRect =
    layerRectOf(LayerPlacement(rect), FRAME).inWholePixelsOf(FRAME)

  private fun layered(
    under: MediaSource,
    placement: LayerPlacement,
    vararg stills: Clip,
    start: Duration = Duration.ZERO,
  ): Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(under))), Track(stills.toList(), start = start, placement = placement)),
      audio = AudioSpec.Remove,
    )

  private suspend fun framesOf(composition: Composition): List<OutputFrame> =
    decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""), SPEC)))

  private fun OutputFrame.pixel(
    x: Int,
    y: Int,
  ): Rgb = at((x + HALF_PIXEL) / width, (y + HALF_PIXEL) / height)

  private fun OutputFrame.assertEdges(
    rect: PixelRect,
    inside: Rgb,
    outside: Rgb,
    clue: String,
  ) {
    val middleX = (rect.left + rect.right) / 2
    val middleY = (rect.top + rect.bottom) / 2
    listOf(
      rect.left + FRINGE to middleY,
      rect.right - 1 - FRINGE to middleY,
      middleX to rect.top + FRINGE,
      middleX to rect.bottom - 1 - FRINGE,
    ).forEach { (x, y) -> withClue("$clue inside at $x, $y") { pixel(x, y).isNear(inside, ENCODE) shouldBe true } }
    listOf(
      rect.left - 1 - FRINGE to middleY,
      rect.right + FRINGE to middleY,
      middleX to rect.top - 1 - FRINGE,
      middleX to rect.bottom + FRINGE,
    ).forEach { (x, y) -> withClue("$clue outside at $x, $y") { pixel(x, y).isNear(outside, ENCODE) shouldBe true } }
  }

  @Test
  fun aStillLayersEdgesLandOnTheSharedWholePixelsAtAnEvenAndAnOddOffset() =
    runTest {
      listOf(EVEN, ODD).forEach { rect ->
        val composition = layered(primary(), LayerPlacement(rect), Clip(flat(rect)))
        framesOf(composition)[MIDDLE_SLOT].assertEdges(pixelsOf(rect), OVER, UNDER, "$rect")
      }
    }

  @Test
  fun aTranslucentStillLayerMixesTheSharedCodeAtAHalfAndAThird() =
    runTest {
      listOf(0.5f, 1f / 3).forEach { opacity ->
        val composition = layered(primary(), LayerPlacement(WIDE, opacity), Clip(flat(WIDE)))
        val read = framesOf(composition)[MIDDLE_SLOT].pixel(CENTRE, CENTRE)
        val expected = dissolvedRgb(UNDER, OVER, layerWeightOf(opacity))
        withClue("opacity $opacity read $read where the shared mix is $expected") {
          read.isNear(expected, ENCODE) shouldBe true
        }
      }
    }

  @Test
  fun aHalfTransparentStillLayerMixesAtItsAlphaTimesTheLayerWeight() =
    runTest {
      listOf(1f, 0.5f).forEach { opacity ->
        val composition = layered(primary(), LayerPlacement(WIDE, opacity), Clip(flat(WIDE, HALF_OVER_ARGB)))
        val read = framesOf(composition)[MIDDLE_SLOT].pixel(CENTRE, CENTRE)
        val expected = dissolvedRgb(UNDER, OVER, layerWeightOf(opacity, (HALF_OVER_ARGB ushr ALPHA_SHIFT) / BYTE_MAX))
        withClue("opacity $opacity read $read where the shared mix is $expected") {
          read.isNear(expected, 2 * ENCODE) shouldBe true
        }
      }
    }

  private class Probe(
    val x: Int,
    val y: Int,
    val expected: Rgb,
    val clue: String,
  )

  private class Oriented(
    val exif: Int,
    val jpeg: Boolean,
    val effects: List<EffectSpec>,
  )

  private fun orientedCases(): List<Oriented> =
    listOf(1, 2, 5, 6).flatMap { exif ->
      listOf(false, true).flatMap { jpeg -> listOf(emptyList(), CROP).map { Oriented(exif, jpeg, it) } }
    }

  private fun orientedStill(case: Oriented): Clip {
    val (exif, jpeg) = case.exif to case.jpeg
    val bytes =
      if (jpeg) {
        OrientedPictures.taggedJpeg(StillExifFixtures.JPEG, exif)
      } else if (exif == 1) {
        OrientedPictures.png()
      } else {
        OrientedPictures.taggedPng(OrientedPictures.png(), exif)
      }
    return Clip(MediaSource.Image(ImageSource.ofBytes(bytes), HOLD), effects = case.effects)
  }

  private fun uprightProbes(case: Oriented): List<Probe> {
    val (exif, jpeg) = case.exif to case.jpeg
    val orientation = PictureOrientation.ofExif(exif)
    val stored = if (jpeg) StillExifFixtures.SIZE else OrientedPictures.SIZE
    val shown = orientation.orientedSize(stored)
    val placement = layerPlacementOf(shown, listOf(case.effects), layerRectOf(LayerPlacement(WIDE), FRAME), FRAME)
    val kept = placement.drawnSize
    val offsetX = (shown.width - kept.width) / 2.0
    val offsetY = (shown.height - kept.height) / 2.0
    val left = placement.drawnRect.left * FRAME.width
    val top = placement.drawnRect.top * FRAME.height
    val width = (placement.drawnRect.right - placement.drawnRect.left) * FRAME.width
    val height = (placement.drawnRect.bottom - placement.drawnRect.top) * FRAME.height
    return listOf(QUARTER, THREE_QUARTERS).flatMap { fy ->
      listOf(QUARTER, THREE_QUARTERS).map { fx ->
        val source =
          orientation.sourceOf((fx * kept.width + offsetX).toInt(), (fy * kept.height + offsetY).toInt(), shown)
        val quadrant = (if (source.y >= stored.height / 2) 2 else 0) + (if (source.x >= stored.width / 2) 1 else 0)
        val argb = OrientedPictures.QUADRANTS[quadrant]
        Probe(
          (left + fx * width).toInt(),
          (top + fy * height).toInt(),
          Rgb((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF),
          "tag $exif jpeg=$jpeg effects=${case.effects} at ($fx, $fy)",
        )
      }
    }
  }

  @Test
  fun aStillLayerShowsUprightAtEveryTagOfAQuarterTurnAndAMirrorInAPngAndAJpeg() =
    runTest {
      orientedCases().forEach { case ->
        val frame = framesOf(layered(primary(), LayerPlacement(WIDE), orientedStill(case)))[MIDDLE_SLOT]
        uprightProbes(case).forEach { probe ->
          val read = frame.pixel(probe.x, probe.y)
          withClue("${probe.clue} read $read against ${probe.expected}") {
            read.isNear(probe.expected, Rgb.DEFAULT_TOLERANCE) shouldBe true
          }
        }
      }
    }

  @Test
  fun aPreviewFrameShowsAStillLayerUprightAtEveryTagOfAQuarterTurnAndAMirrorInAPngAndAJpeg() =
    runTest {
      orientedCases().forEach { case ->
        val composition = layered(primary(), LayerPlacement(WIDE), orientedStill(case))
        val preview = previewWith(composition)
        try {
          val frame = preview.frameAt(slotTime(MIDDLE_SLOT)).shouldNotBeNull()
          uprightProbes(case).forEach { probe ->
            val read = frame.at((probe.x + HALF_PIXEL) / frame.size.width, (probe.y + HALF_PIXEL) / frame.size.height)
            withClue("${probe.clue} read $read against ${probe.expected}") {
              read.isNear(probe.expected, Rgb.DEFAULT_TOLERANCE) shouldBe true
            }
          }
        } finally {
          preview.release()
        }
      }
    }

  @Test
  fun aHeicStillLayerDrawsWhereTheBrowserDecodesHeicAndIsRefusedLikeOnThePrimaryWhereItDoesNot() =
    runTest {
      val heic = MediaSource.Image(ImageSource.ofBytes(StillExifFixtures.HEIC), HOLD)
      val filmstrip = webCodecsFilmstrip()
      val alone = filmstrip.plan(Composition(listOf(Track(listOf(Clip(heic)))), audio = AudioSpec.Remove), SPEC)
      val layer = layered(primary(), LayerPlacement(WIDE), Clip(heic))

      val verdict = filmstrip.plan(layer, SPEC)

      if (alone is Verdict.Incapable) {
        verdict.shouldBeInstanceOf<Verdict.Incapable>()
        verdict.reasons.map { it.message }.toSet() shouldBe alone.reasons.map { it.message }.toSet()
      } else {
        verdict.shouldNotBeInstanceOf<Verdict.Incapable>()
        exportOf(layer, MediaSink.Uri(""), SPEC)
      }
    }

  @Test
  fun aDisplayP3StillLayerIsDrawnInTheSrgbCodesCoreConvertsItTo() =
    runTest {
      val picture = IccPictures.DISPLAY_P3
      val pixels = pixelsOf(WIDE)
      val bytes = picture.pngOf(Size(pixels.width, pixels.height))
      val argb = pictureSrgbCodes(pictureColor(bytes), intArrayOf(picture.texel)).single()
      val expected = Rgb((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)
      val still = Clip(MediaSource.Image(ImageSource.ofBytes(bytes), HOLD))

      val read = framesOf(layered(primary(), LayerPlacement(WIDE), still))[MIDDLE_SLOT].pixel(CENTRE, CENTRE)

      withClue("read $read against $expected") { read.isNear(expected, ENCODE) shouldBe true }
    }

  private suspend fun layerSlots(composition: Composition): LongRange =
    engine()
      .resolve(composition, SPEC)
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition.tracks[1]
      .layerSlotsOf(RATE)
      .single()

  @Test
  fun aStillLayerDrawsOnItsOwnSlotsAndHoldsThroughTrimAndSpeed() =
    runTest {
      val timed = layered(primary(), LayerPlacement(WIDE), Clip(flat(WIDE, hold = LAYER_HOLD)), start = LAYER_START)
      val run = layerSlots(timed)
      val frames = framesOf(timed)
      listOf(run.first - 1, run.last + 1).forEach { slot ->
        withClue("outside slot $slot of $run") {
          frames[slot.toInt()].pixel(CENTRE, CENTRE).isNear(UNDER, ENCODE) shouldBe true
        }
      }
      listOf(run.first, run.last).forEach { slot ->
        withClue("inside slot $slot of $run") {
          frames[slot.toInt()].pixel(CENTRE, CENTRE).isNear(OVER, ENCODE) shouldBe true
        }
      }

      val held =
        Clip(
          flat(WIDE, hold = 2.seconds),
          trim = TimeRange(500.milliseconds, 1_500.milliseconds),
          speed = ClipSpeed.Constant(2.0),
        )
      val outlasting = layered(primary(), LayerPlacement(WIDE), held)
      val heldRun = layerSlots(outlasting)
      val heldFrames = framesOf(outlasting)
      heldFrames.size shouldBe HELD_FRAMES
      listOf(heldRun.first, PRIMARY_FRAMES + 2L, heldRun.last).forEach { slot ->
        withClue("held slot $slot of $heldRun") {
          heldFrames[slot.toInt()].pixel(CENTRE, CENTRE).isNear(OVER, ENCODE) shouldBe true
        }
        withClue("held primary at slot $slot") {
          heldFrames[slot.toInt()].pixel(1, 1).isNear(UNDER, ENCODE) shouldBe true
        }
      }
    }

  @Test
  fun aStillLayerSitsUnderALaterLayerAndOverAStillPrimary() =
    runTest {
      val top = Track(listOf(Clip(flat(ODD, TOP_ARGB))), placement = LayerPlacement(ODD))
      val stacked =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(primary()))),
              Track(listOf(Clip(flat(EVEN))), placement = LayerPlacement(EVEN)),
              top,
            ),
          audio = AudioSpec.Remove,
        )
      val overlap = pixelsOf(ODD)
      val read = framesOf(stacked)[MIDDLE_SLOT].pixel(overlap.left + FRINGE + 2, overlap.top + FRINGE + 2)
      withClue("read $read at $overlap") { read.isNear(TOP, 2 * ENCODE) shouldBe true }

      val still = MediaSource.Image(ImageSource.ofBytes(OverlayPixels.pngOf(FRAME, UNDER_ARGB)), HOLD)
      framesOf(layered(still, LayerPlacement(EVEN), Clip(flat(EVEN))))[MIDDLE_SLOT]
        .assertEdges(pixelsOf(EVEN), OVER, UNDER, "over a still primary")
    }

  @Test
  fun aStillOnAnAudioTrackBesideAStillLayerDrawsNothing() =
    runTest {
      val with =
        Composition(
          tracks =
            layered(primary(), LayerPlacement(WIDE), Clip(flat(WIDE))).tracks +
              Track(listOf(Clip(flat(WIDE, TOP_ARGB))), content = TrackContent.Audio),
          audio = AudioSpec.Remove,
        )

      val frame = framesOf(with)[MIDDLE_SLOT]

      frame.pixel(CENTRE, CENTRE).isNear(OVER, ENCODE) shouldBe true
    }

  @Test
  fun aStillOnAnAudioTrackBesideAStillLayerLeavesThePrimarysSoundAlone() =
    runTest {
      val sounding =
        MediaSource.ofBytes(makeClipWithAudioTracks(listOf(ToneTrack({ TONE_HZ })), frames = PRIMARY_FRAMES))
      val without =
        Composition(
          listOf(Track(listOf(Clip(sounding))), Track(listOf(Clip(flat(WIDE))), placement = LayerPlacement(WIDE))),
        )
      val beside = Composition(without.tracks + Track(listOf(Clip(flat(WIDE, TOP_ARGB))), content = TrackContent.Audio))

      val alone = rmsOf(without)
      val bedded = rmsOf(beside)

      (alone > MIN_RMS) shouldBe true
      (abs(bedded - alone) <= alone * RMS_DRIFT) shouldBe true
    }

  private suspend fun rmsOf(composition: Composition): Float {
    val audio = decodeAudioSamples(outputOf(exportOf(composition, MediaSink.Uri(""), autoAudioSpec())))
    return ToneAnalysis.rmsOver(audio.samples, 0, audio.samples.size)
  }

  @Test
  fun aStillLayerClosesEveryStillItOpened() =
    runTest {
      val clips = List(LAYER_STILLS) { Clip(flat(WIDE, argb = OVER_ARGB + it, hold = STILL_SLOT)) }
      val render = renderOf(layered(primary(), LayerPlacement(WIDE), *clips.toTypedArray()), SPEC)
      val stills = StillSamples(render.textureSide)
      val sources = SourceCache()
      var compositor: BrowserCompositor? = null
      val pipeline =
        BrowserPipeline(render, sources, stills, compositorOf = {
          BrowserCompositor
            .create(
              render.width,
              render.height,
              render.fill,
              render.hdrTransfer,
            ).also { compositor = it }
        })
      try {
        pipeline.run { _, _ -> }
      } finally {
        sources.close()
      }

      stills.held shouldBe 0
      stills.peakHeld shouldBe 1
      (stills.decodes <= LAYER_STILLS) shouldBe true
      compositor.shouldNotBeNull().peakStillTextures shouldBe 1
    }

  @Test
  fun aLoopingLayerOfAStillAndAClipDrawsEachPassAndHoldsOneStillTexture() =
    runTest {
      val video = MediaSource.ofBytes(makeClip(SIDE, SIDE, LOOP_SPAN, RATE) { _, _ -> TOP })
      val layer =
        Track(
          listOf(Clip(flat(WIDE, hold = LOOP_STILL_HOLD)), Clip(video)),
          looping = true,
          placement = LayerPlacement(WIDE),
        )
      val composition =
        Composition(tracks = listOf(Track(listOf(Clip(primary()))), layer), audio = AudioSpec.Remove)

      val frames = framesOf(composition)
      listOf(1 to OVER, 5 to TOP, 9 to OVER, 13 to TOP, 17 to OVER).forEach { (slot, colour) ->
        withClue("pass slot $slot") { frames[slot].pixel(CENTRE, CENTRE).isNear(colour, ENCODE) shouldBe true }
      }

      val render = renderOf(composition, SPEC)
      render.layers
        .first()
        .clips
        .count { it.source is MediaSource.Image } shouldBe LOOP_PASSES
      val stills = StillSamples(render.textureSide)
      val sources = SourceCache()
      var compositor: BrowserCompositor? = null
      val pipeline =
        BrowserPipeline(render, sources, stills, compositorOf = {
          BrowserCompositor
            .create(render.width, render.height, render.fill, render.hdrTransfer)
            .also { compositor = it }
        })
      try {
        pipeline.run { _, _ -> }
      } finally {
        sources.close()
      }

      stills.held shouldBe 0
      (stills.decodes <= LOOP_PASSES).shouldBe(true)
      compositor.shouldNotBeNull().peakStillTextures shouldBe 1
    }

  private suspend fun previewWith(composition: Composition): BrowserPreview =
    engine()
      .resolve(composition, SPEC)
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition
      .toBrowserPreview(composition)

  private fun slotTime(slot: Int): Duration = (slot * MILLIS_PER_SECOND / RATE_FPS).milliseconds

  private companion object {
    const val RATE_FPS = 25
    const val TONE_HZ = 440.0
    const val MILLIS_PER_SECOND = 1_000
    val RATE = FrameRate.of(RATE_FPS)
    val SPEC =
      ExportSpec(
        videoCodec = VideoCodec.H264,
        audioCodec = AudioCodec.None,
        videoRate = VideoRate.Fixed(MEASURING_BITRATE),
        frameRate = RATE,
      )
    val UNDER = Rgb(60, 100, 160)
    val OVER = Rgb(200, 160, 60)
    val TOP = Rgb(40, 150, 200)
    const val UNDER_ARGB = 0xFF3C64A0.toInt()
    const val OVER_ARGB = 0xFFC8A03C.toInt()
    const val HALF_OVER_ARGB = 0x80C8A03C.toInt()
    const val TOP_ARGB = 0xFF2896C8.toInt()
    const val ALPHA_SHIFT = 24
    const val BYTE_MAX = 255.0
    const val MIN_RMS = 0.01f
    const val RMS_DRIFT = 0.05f
    val CROP = listOf<EffectSpec>(Crop(AspectRatio(4, 3), Fit.Crop))
    val EVEN = NormalizedRect(16f / 64, 16f / 64, 48f / 64, 48f / 64)
    val ODD = NormalizedRect(17f / 64, 19f / 64, 47f / 64, 49f / 64)
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val FRAME = Size(SIDE, SIDE)
    val HOLD = 1.seconds
    val LAYER_HOLD = 320.milliseconds
    val STILL_SLOT = 40.milliseconds
    val LAYER_START = 200.milliseconds
    const val SIDE = 64
    const val PRIMARY_FRAMES = 20
    const val HELD_FRAMES = 25
    const val LAYER_STILLS = 20
    const val LOOP_SPAN = 4
    const val LOOP_PASSES = 3
    val LOOP_STILL_HOLD = 160.milliseconds
    const val MIDDLE_SLOT = 10
    const val CENTRE = 32
    const val FRINGE = 1
    const val ENCODE = 4
    const val QUARTER = 0.25
    const val THREE_QUARTERS = 0.75
    const val HALF_PIXEL = 0.5
  }
}
