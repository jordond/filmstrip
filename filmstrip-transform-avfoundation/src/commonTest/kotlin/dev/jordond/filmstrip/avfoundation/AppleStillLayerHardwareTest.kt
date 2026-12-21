package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.ThreeAudio
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerPlacementOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.layerSlotsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleStillLayerHardwareTest : AppleOverlayIccCase() {
  @Test
  fun `a still layer's edges land on the shared pixels at an even and an odd offset`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val alone = lumaAt(compositionOf { clip(under) { trim(Duration.ZERO, 1.seconds) } }, MIDDLE_SLOT)
      val inside = greyOf(PANEL_CODE, PANEL_CODE, PANEL_CODE)
      listOf(EVEN, ODD).forEach { rect ->
        val pixels = pixelsOf(rect)
        val opaque = lumaAt(layered(under, LayerPlacement(rect), flat(rect, PANEL)), MIDDLE_SLOT)
        val middleX = (pixels.left + pixels.right) / 2
        val middleY = (pixels.top + pixels.bottom) / 2
        listOf(pixels.left to middleY, pixels.right - 1 to middleY, middleX to pixels.top, middleX to pixels.bottom - 1)
          .forEach { (x, y) -> assertNear(opaque[x, y], inside, "inside the edge of $rect at ($x,$y)") }
        listOf(pixels.left - 1 to middleY, pixels.right to middleY, middleX to pixels.top - 1, middleX to pixels.bottom)
          .forEach { (x, y) ->
            withClue(
              "the primary at ($x,$y) differs from the still",
            ) { abs(alone[x, y] - inside) shouldBeGreaterThan 8 }
            assertNear(opaque[x, y], alone[x, y], "outside the edge of $rect at ($x,$y)")
          }
      }
    }

  @Test
  fun `a translucent still layer mixes the shared code at a half and a third`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val pixels = pixelsOf(EVEN)
      val x = (pixels.left + pixels.right) / 2
      val y = (pixels.top + pixels.bottom) / 2
      val alone = lumaAt(compositionOf { clip(under) { trim(Duration.ZERO, 1.seconds) } }, MIDDLE_SLOT)
      val opaque = lumaAt(layered(under, LayerPlacement(EVEN), flat(EVEN, PANEL)), MIDDLE_SLOT)
      listOf(0.5f, 1f / 3).forEach { opacity ->
        val mixed = lumaAt(layered(under, LayerPlacement(EVEN, opacity), flat(EVEN, PANEL)), MIDDLE_SLOT)
        assertNear(mixed[x, y], dissolvedCode(alone[x, y], opaque[x, y], layerWeightOf(opacity)), "opacity $opacity")
      }
    }

  @Test
  fun `a still layer with alpha mixes by its alpha and the layer's opacity`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val pixels = pixelsOf(EVEN)
      val middleX = (pixels.left + pixels.right) / 2
      val middleY = (pixels.top + pixels.bottom) / 2
      val alone = lumaAt(compositionOf { clip(under) { trim(Duration.ZERO, 1.seconds) } }, MIDDLE_SLOT)
      val opaque = lumaAt(layered(under, LayerPlacement(EVEN), flat(EVEN, PANEL)), MIDDLE_SLOT)
      val mixed = lumaAt(layered(under, LayerPlacement(EVEN, HALF), flat(EVEN, TRANSLUCENT)), MIDDLE_SLOT)
      val weight = layerWeightOf(HALF, (TRANSLUCENT ushr ALPHA_SHIFT) / BYTE_MAX)

      assertNear(
        mixed[middleX, middleY],
        dissolvedCode(alone[middleX, middleY], opaque[middleX, middleY], weight),
        "a half transparent still",
      )
    }

  @Test
  fun `a still layer shows upright at every tag of a quarter turn and a mirror inside bars and under a crop`() =
    runTest(timeout = TIMEOUT) {
      val layerRect = layerRectOf(LayerPlacement(WIDE), WIPE_SIZE)
      val jpeg = quarteredJpeg()
      val png = OrientedPictures.png()
      val crop = listOf<EffectSpec>(Crop(AspectRatio(4, 3), Fit.Crop))
      val under = primary()
      listOf(1, 2, 5, 6)
        .flatMap { exif -> listOf(Triple(exif, true, jpeg), Triple(exif, false, png)) }
        .forEach { (exif, isJpeg, bytes) ->
          val orientation = PictureOrientation.ofExif(exif)
          val tagged = if (isJpeg) OrientedPictures.taggedJpeg(bytes, exif) else OrientedPictures.taggedPng(bytes, exif)
          val stored = if (isJpeg) QUARTERED_SIZE else OrientedPictures.SIZE
          val shown = orientation.orientedSize(stored)
          listOf(emptyList<EffectSpec>(), crop).forEach { effects ->
            val still = Clip(MediaSource.Image(ImageSource.ofBytes(tagged), 1.seconds), effects = effects)
            val composition =
              compositionOf {
                clip(under) { trim(Duration.ZERO, 1.seconds) }
                track {
                  placement(WIDE)
                  clip(still)
                }
              }
            val frame = probeAt(composition, MIDDLE_SLOT)
            val placement = layerPlacementOf(shown, listOf(effects), layerRect, WIPE_SIZE)
            val kept = placement.drawnSize
            val offsetX = (shown.width - kept.width) / 2.0
            val offsetY = (shown.height - kept.height) / 2.0
            for (fy in listOf(NEAR, FAR)) {
              for (fx in listOf(NEAR, FAR)) {
                val source =
                  orientation.sourceOf(
                    (fx * kept.width + offsetX).toInt(),
                    (fy * kept.height + offsetY).toInt(),
                    shown,
                  )
                val quadrant =
                  (if (source.y >= stored.height / 2) 2 else 0) + (if (source.x >= stored.width / 2) 1 else 0)
                val argb = OrientedPictures.QUADRANTS[quadrant]
                val expected = Triple((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)
                val read =
                  frame.average(
                    placement.drawnRect.left + fx * (placement.drawnRect.right - placement.drawnRect.left),
                    placement.drawnRect.top + fy * (placement.drawnRect.bottom - placement.drawnRect.top),
                  )
                withClue("tag $exif jpeg=$isJpeg effects=$effects at ($fx, $fy) read $read against $expected") {
                  (
                    distance(
                      read,
                      expected,
                    ) <= if (effects.isEmpty()) COLOR_TOLERANCE else CROPPED_TOLERANCE
                  ).shouldBeTrue()
                }
              }
            }
          }
        }
    }

  @Test
  fun `a described still on a layer reads like the same still on the primary in the composition's colour space`() =
    runTest(timeout = TIMEOUT) {
      val misses = mutableListOf<String>()
      for (keepsPq in listOf(false, true)) {
        for (picture in ICC_TAGGED) {
          val still = MediaSource.Image(ImageSource.ofBytes(picture.bytes), 1.seconds)
          val frame = probeAt(layered(primary(), LayerPlacement(WIDE), still), MIDDLE_SLOT, keepsPq)
          val read = frame.average(0.5f, 0.5f).toList()
          val alone = probeAt(compositionOf { image(ImageSource.ofBytes(picture.bytes), 1.seconds) }, 0, keepsPq)
          val expected = alone.average(0.5f, 0.5f).toList()
          if (read.indices.any { abs(read[it] - expected[it]) > CHANNEL_DRIFT }) {
            misses += "the ${picture.name} still read $read on a layer and $expected on the primary, pq=$keepsPq"
          }
        }
      }

      withClue(misses.joinToString("\n")) { misses.isEmpty().shouldBeTrue() }
    }

  @Test
  fun `a still layer is laid in time and holds under a trim and a speed`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val pixels = pixelsOf(EVEN)
      val x = (pixels.left + pixels.right) / 2
      val y = (pixels.top + pixels.bottom) / 2
      val inside = greyOf(PANEL_CODE, PANEL_CODE, PANEL_CODE)
      val alone = compositionOf { clip(under) { trim(Duration.ZERO, 1.seconds) } }

      fun timed(
        start: Duration,
        trim: TimeRange,
      ) = compositionOf {
        clip(under) { trim(Duration.ZERO, 1.seconds) }
        track {
          start(start)
          placement(EVEN)
          clip(
            Clip(
              MediaSource.Image(flat(EVEN, PANEL).image, 2.seconds),
              trim = trim,
              speed = ClipSpeed.Constant(2.0),
            ),
          )
        }
      }

      listOf(
        timed(LAYER_START, TimeRange.of(500.milliseconds, 1_000.milliseconds)),
        timed(Duration.ZERO, TimeRange.of(500.milliseconds, 1_500.milliseconds)),
      ).forEach { composition ->
        val run = resolvedOf(composition).tracks[1].layerSlotsOf(RATE).single()
        listOf(run.first - 1, run.last + 1)
          .filter { it >= 0 && it < FRAMES_IN_PRIMARY }
          .forEach { slot ->
            assertNear(
              lumaAt(composition, slot.toInt())[x, y],
              lumaAt(alone, slot.toInt())[x, y],
              "slot $slot outside $run",
            )
          }
        listOf(run.first, run.last).forEach { slot ->
          assertNear(lumaAt(composition, slot.toInt())[x, y], inside, "slot $slot inside $run")
        }
      }
    }

  @Test
  fun `a still layer sits under a later layer and a still on an audio track draws nothing`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val even = pixelsOf(EVEN)
      val odd = pixelsOf(ODD)
      val composition =
        compositionOf {
          clip(under) { trim(Duration.ZERO, 1.seconds) }
          track {
            placement(EVEN)
            clip(flat(EVEN, PANEL))
          }
          track(TrackContent.Video) {
            placement(ODD)
            clip(flat(ODD, TOP))
          }
          track(TrackContent.Audio) {
            clip(flat(EVEN, TOP))
          }
        }
      val read = lumaAt(composition, MIDDLE_SLOT)

      assertNear(
        read[odd.left + 4, odd.top + 4],
        greyOf(TOP_CODE, TOP_CODE, TOP_CODE),
        "the later layer over the overlap",
      )
      assertNear(
        read[even.left + 4, even.top + 4],
        greyOf(PANEL_CODE, PANEL_CODE, PANEL_CODE),
        "the still outside the overlap",
      )
    }

  @Test
  fun `a still layer lies over a still primary`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(EVEN)
      val x = (pixels.left + pixels.right) / 2
      val y = (pixels.top + pixels.bottom) / 2
      val primaryStill = MediaSource.Image(ImageSource.ofBytes(OverlayPixels.pngOf(WIPE_SIZE, TOP)), 1.seconds)
      val alone = lumaAt(compositionOf { clip(primaryStill) }, MIDDLE_SLOT)
      val over =
        lumaAt(
          compositionOf {
            clip(primaryStill)
            track {
              placement(EVEN)
              clip(flat(EVEN, PANEL))
            }
          },
          MIDDLE_SLOT,
        )

      assertNear(over[x, y], greyOf(PANEL_CODE, PANEL_CODE, PANEL_CODE), "the still layer inside")
      assertNear(over[pixels.left - 1, y], alone[pixels.left - 1, y], "the still primary beside it")
    }

  @Test
  fun `a still on an audio track beside a still layer leaves the primary's sound alone`() =
    runTest(timeout = TIMEOUT) {
      val sounding = MediaSource.ofPath(fixture(ThreeAudio.FILE_NAME))
      val without =
        compositionOf {
          clip(sounding)
          track {
            placement(EVEN)
            clip(flat(EVEN, PANEL))
          }
        }
      val beside = Composition(without.tracks + Track(listOf(Clip(flat(EVEN, TOP))), content = TrackContent.Audio))

      val alone = rmsOf(without)
      val bedded = rmsOf(beside)

      (alone > MIN_RMS).shouldBeTrue()
      (abs(bedded - alone) <= alone * RMS_DRIFT).shouldBeTrue()
    }

  private suspend fun rmsOf(composition: Composition): Float {
    val lowered = loweredOf(composition)
    val samples = withContext(Dispatchers.Default) { mixedAudioOf(lowered.composition, lowered.audioMix).samples }
    lowered.discard()
    return ToneAnalysis.rmsOver(samples, 0, samples.size)
  }

  private suspend fun primary(): MediaSource = patternClip(DARK, "layer-dark", FRAMES)

  private fun flat(
    rect: NormalizedRect,
    argb: Int,
  ): MediaSource.Image {
    val pixels = pixelsOf(rect)
    return MediaSource.Image(
      ImageSource.ofBytes(OverlayPixels.pngOf(Size(pixels.width, pixels.height), argb)),
      1.seconds,
    )
  }

  private fun layered(
    under: MediaSource,
    placement: LayerPlacement,
    still: MediaSource.Image,
  ): Composition =
    compositionOf {
      clip(under) { trim(Duration.ZERO, 1.seconds) }
      track {
        placement(placement)
        clip(still)
      }
    }

  private suspend fun loweredOf(
    composition: Composition,
    keepsPq: Boolean = false,
  ): AvComposition =
    withContext(Dispatchers.Default) {
      val resolved = resolvedOf(composition)
      (if (keepsPq) resolved.keepingPq() else resolved).toAvComposition()
    }

  private fun ResolvedComposition.keepingPq(): ResolvedComposition =
    ResolvedComposition(
      tracks = tracks,
      compositionEffects = compositionEffects,
      output = output,
      layoutSize = layoutSize,
      fill = fill,
      duration = duration,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = HdrTransfer.Pq,
      path = path,
      audio = audio,
      adjustments = adjustments,
      encoderName = encoderName,
      naturalSize = naturalSize,
      copyPrefix = copyPrefix,
      mixAudioEffects = mixAudioEffects,
      previewClock = previewClock,
    )

  private suspend fun lumaAt(
    composition: Composition,
    slot: Int,
  ): Luma {
    val lowered = loweredOf(composition)
    val read = lowered.lumaAt(outputSlotTime(slot.toLong(), RATE))
    lowered.chainFailure().shouldBeNull()
    return read
  }

  private suspend fun probeAt(
    composition: Composition,
    slot: Int,
    keepsPq: Boolean = false,
  ): FrameProbe {
    val lowered = loweredOf(composition, keepsPq)
    val read = frameOf(lowered.composition, lowered.videoComposition, outputSlotTime(slot.toLong(), RATE))
    lowered.chainFailure().shouldBeNull()
    return read
  }

  private suspend fun resolvedOf(composition: Composition): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, SPEC)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private fun pixelsOf(rect: NormalizedRect): PixelRect =
    layerRectOf(LayerPlacement(rect), WIPE_SIZE).inWholePixelsOf(WIPE_SIZE)

  private fun assertNear(
    read: Int,
    expected: Int,
    what: String,
  ) {
    withClue("$what read $read against $expected") { (abs(read - expected) <= RAW_TOLERANCE).shouldBeTrue() }
  }

  private companion object {
    const val FRAMES = 36
    const val FRAMES_IN_PRIMARY = 30
    const val MIN_RMS = 0.01f
    const val RMS_DRIFT = 0.05f
    const val MIDDLE_SLOT = 15
    const val DARK = 15
    const val RAW_TOLERANCE = 2
    const val HALF = 0.5f
    const val CROPPED_TOLERANCE = 2 * COLOR_TOLERANCE
    const val NEAR = 0.25f
    const val FAR = 0.75f
    const val BYTE_MAX = 255.0
    const val PANEL_CODE = 0xE0
    const val TOP_CODE = 0x30
    const val PANEL = 0xFFE0E0E0.toInt()
    const val TOP = 0xFF303030.toInt()
    const val TRANSLUCENT = 0x80E0E0E0.toInt()
    val RATE = FrameRate.of(30)
    val LAYER_START = 200.milliseconds
    val EVEN = NormalizedRect(80f / 320, 36f / 180, 240f / 320, 144f / 180)
    val ODD = NormalizedRect(161f / 320, 91f / 180, 301f / 320, 171f / 180)
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val SPEC = ExportSpec(heightPx = 180, videoRate = VideoRate.Fixed(COLOR_READ_BITRATE)).withFrameRate(RATE)
  }
}
