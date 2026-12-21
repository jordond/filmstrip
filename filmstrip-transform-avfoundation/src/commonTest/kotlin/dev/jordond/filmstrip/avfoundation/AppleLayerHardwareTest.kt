package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleLayerHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }
  private val panel = MediaSource.Solid(PANEL, 1.seconds)

  @Test
  fun `a layer's edges land on the shared whole pixels at an even and an odd offset`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val alone = at(compositionOf { clip(under) }, MIDDLE_SLOT)
      listOf(EVEN to "even", ODD to "odd").forEach { (rect, parity) ->
        val pixels = pixelsOf(rect)
        withClue("the $parity rect's origin") { (pixels.left % 2 == 1) shouldBe (parity == "odd") }
        at(layered(under, LayerPlacement(rect), panel), MIDDLE_SLOT)
          .assertEdges(pixels, alone, greyOf(PANEL), "the $parity rect")
      }
    }

  @Test
  fun `a translucent layer mixes the shared code at a half and a third`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val over = patternClip(BRIGHT, "layer-bright", FRAMES)
      val pixels = pixelsOf(WIDE)
      val alone = at(compositionOf { clip(under) }, MIDDLE_SLOT)
      val opaque = at(layered(under, LayerPlacement(WIDE), over), MIDDLE_SLOT)
      listOf(0.5f, 1f / 3).forEach { opacity ->
        val mixed = at(layered(under, LayerPlacement(WIDE, opacity), over), MIDDLE_SLOT)
        val weight = layerWeightOf(opacity)
        mixed.assertMix(pixels, alone, opaque, weight, "opacity $opacity")
      }
    }

  @Test
  fun `a translucent solid layer mixes by its alpha and the layer's opacity`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val pixels = pixelsOf(WIDE)
      val alone = at(compositionOf { clip(under) }, MIDDLE_SLOT)
      val opaque = Luma(WIPE_SIZE.width, WIPE_SIZE.height) { _, _ -> greyOf(TRANSLUCENT) }
      val solid = MediaSource.Solid(TRANSLUCENT, 1.seconds)
      val mixed = at(layered(under, LayerPlacement(WIDE, HALF), solid), MIDDLE_SLOT)
      val weight = layerWeightOf(HALF, TRANSLUCENT.alpha / BYTE_MAX)

      mixed.assertMix(pixels, alone, opaque, weight, "a solid at alpha ${TRANSLUCENT.alpha}")
    }

  @Test
  fun `bars inside the rect read the primary and a cropping clip stops at the rect`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val tall = patternClip(BRIGHT, "layer-tall", FRAMES, TALL)
      val pixels = pixelsOf(WIDE)
      val alone = at(compositionOf { clip(under) }, MIDDLE_SLOT)
      val contained = at(layered(under, LayerPlacement(WIDE), tall), MIDDLE_SLOT)
      val y = (pixels.top + pixels.bottom) / 2
      val x = (pixels.left + pixels.right) / 2
      assertCode(contained[pixels.left, y], alone[pixels.left, y], "the bar at the rect's left edge")
      abs(contained[x, y] - alone[x, y]) shouldBeGreaterThan MIN_CONTRAST

      val cropping =
        compositionOf {
          clip(under) { trim(Duration.ZERO, 1.seconds) }
          track {
            placement(WIDE)
            clip(tall) {
              trim(Duration.ZERO, 1.seconds)
              effects { add(Scale(pixels.height, Fit.Crop)) }
            }
          }
        }
      val cropped = at(cropping, MIDDLE_SLOT)
      listOf(pixels.top, pixels.bottom - 1).forEach { row ->
        withClue("the cropped clip covers row $row") { abs(cropped[x, row] - alone[x, row]) shouldBeGreaterThan 0 }
      }
      listOf(pixels.top - 1, pixels.bottom).forEach { row ->
        assertCode(cropped[x, row], alone[x, row], "the cropped clip stops before row $row")
      }
    }

  @Test
  fun `the slots before and after a layer equal the primary alone`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val composition =
        compositionOf {
          clip(under) { trim(Duration.ZERO, 1.seconds) }
          track {
            start(LAYER_START)
            placement(EVEN)
            solid(PANEL, LAYER_LENGTH)
          }
        }
      val alone = compositionOf { clip(under) { trim(Duration.ZERO, 1.seconds) } }
      listOf(BEFORE_SLOT, AFTER_SLOT).forEach { slot ->
        assertFrameNear(at(composition, slot), at(alone, slot), RAW_TOLERANCE, "slot $slot")
      }
      val pixels = pixelsOf(EVEN)
      val inside = at(composition, INSIDE_SLOT)
      assertCode(inside[pixels.left, pixels.top], greyOf(PANEL), "slot $INSIDE_SLOT inside the layer")
    }

  @Test
  fun `a layer outlasting the primary shows over its held last frame`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val last = at(compositionOf { clip(under) { trim(Duration.ZERO, 1.seconds) } }, LAST_PRIMARY_SLOT)
      val outlasting =
        compositionOf {
          clip(under) { trim(Duration.ZERO, 1.seconds) }
          track {
            start(OUTLASTING_START)
            placement(EVEN)
            solid(PANEL, 1.seconds)
          }
        }

      at(outlasting, HELD_SLOT).assertEdges(pixelsOf(EVEN), last, greyOf(PANEL), "a held slot")
    }

  @Test
  fun `two layers overlap in list order`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val composition =
        compositionOf {
          clip(under) { trim(Duration.ZERO, 1.seconds) }
          track {
            placement(EVEN)
            solid(PANEL, 1.seconds)
          }
          track(TrackContent.Video) {
            placement(ODD)
            solid(TOP_PANEL, 1.seconds)
          }
        }
      val even = pixelsOf(EVEN)
      val odd = pixelsOf(ODD)
      val read = at(composition, MIDDLE_SLOT)

      assertCode(read[odd.left, odd.top], greyOf(TOP_PANEL), "the overlap")
      assertCode(read[even.left, even.top], greyOf(PANEL), "the lower layer outside the overlap")
    }

  @Test
  fun `a composition colour effect reaches the layer`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val dimmer = Brightness(DIMMER)
      val pixels = pixelsOf(EVEN)
      val alone =
        at(
          compositionOf {
            clip(under) { trim(Duration.ZERO, 1.seconds) }
            effects { add(dimmer) }
          },
          MIDDLE_SLOT,
        )
      val composition =
        compositionOf {
          clip(under) { trim(Duration.ZERO, 1.seconds) }
          effects { add(dimmer) }
          track {
            placement(EVEN)
            clip(panel)
          }
        }

      val read = at(composition, MIDDLE_SLOT)
      val inside = read[(pixels.left + pixels.right) / 2, (pixels.top + pixels.bottom) / 2]
      withClue("the layer is dimmed") { inside shouldBeLessThan greyOf(PANEL) - MIN_CONTRAST }
      read.assertEdges(pixels, alone, inside, "the dimmed layer")
    }

  @Test
  fun `a layer over a primary fading in from the fill stays unfaded`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val fading =
        compositionOf {
          clip(under) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.Dissolve, FADE)
          }
          fill(Fill.Solid(FILL))
        }
      val composition =
        compositionOf {
          clip(under) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.Dissolve, FADE)
          }
          fill(Fill.Solid(FILL))
          track {
            placement(EVEN)
            clip(panel)
          }
        }

      val faded = at(fading, FADE_SLOT)
      at(composition, FADE_SLOT).assertEdges(pixelsOf(EVEN), faded, greyOf(PANEL), "the fade's middle")
    }

  @Test
  fun `an sdr layer over a tone mapped hdr primary mixes in codes`() =
    runTest(timeout = TIMEOUT) {
      val hdr = MediaSource.ofPath(hdrFixture(HdrTransfer.Pq))
      val over = patternClip(BRIGHT, "layer-bright", FRAMES)
      val pixels = pixelsOf(WIDE)

      fun edit(placement: LayerPlacement?): Composition =
        compositionOf {
          clip(hdr) { trim(Duration.ZERO, 1.seconds) }
          if (placement != null) {
            track {
              placement(placement)
              clip(over) { trim(Duration.ZERO, 1.seconds) }
            }
          }
        }
      val alone = at(edit(null), MIDDLE_SLOT, MAPPED)
      val opaque = at(edit(LayerPlacement(WIDE)), MIDDLE_SLOT, MAPPED)
      val mixed = at(edit(LayerPlacement(WIDE, HALF)), MIDDLE_SLOT, MAPPED)

      mixed.assertMix(pixels, alone, opaque, layerWeightOf(HALF), "a tone mapped primary")
    }

  @Test
  fun `the export carries the layer the chain draws`() =
    runTest(timeout = TIMEOUT) {
      val under = primary()
      val over = patternClip(BRIGHT, "layer-bright", FRAMES)
      val edit = layered(under, LayerPlacement(WIDE, HALF), over)
      val raw = at(edit, MIDDLE_SLOT)
      val path = TestScratch.directory + "filmstrip-apple-layer-export.mp4"
      filmstrip.exportOrFail(edit, SPEC, path)
      try {
        val read = WipeRead(path, videoSamplesOf(path).map { it.at }).probe(MIDDLE_SLOT.toLong()).luma()
        val pixels = pixelsOf(WIDE)
        val inside =
          PixelRect(
            pixels.left + EDGE_MARGIN,
            pixels.top + EDGE_MARGIN,
            pixels.right - EDGE_MARGIN,
            pixels.bottom - EDGE_MARGIN,
          )
        listOf(
          (inside.left + inside.right) / 2 to (inside.top + inside.bottom) / 2,
          inside.left to inside.top,
          pixels.left / 2 to pixels.top / 2,
        ).forEach { (x, y) ->
          withClue("($x,$y) exported ${read[x, y]} against ${raw[x, y]}") {
            (abs(read[x, y] - raw[x, y]) <= READ_TOLERANCE).shouldBeTrue()
          }
        }
      } finally {
        NSFileManager.defaultManager.removeItemAtPath(path, error = null)
      }
    }

  private suspend fun primary(): MediaSource = patternClip(DARK, "layer-dark", FRAMES)

  private fun layered(
    under: MediaSource,
    placement: LayerPlacement,
    source: MediaSource,
  ): Composition =
    compositionOf {
      clip(under) { trim(Duration.ZERO, 1.seconds) }
      track {
        placement(placement)
        clip(source) { if (source !is MediaSource.Solid) trim(Duration.ZERO, 1.seconds) }
      }
    }

  private suspend fun at(
    composition: Composition,
    slot: Int,
    spec: ExportSpec = SPEC,
  ): Luma {
    val lowered = withContext(Dispatchers.Default) { resolvedOf(composition, spec).toAvComposition() }
    val read = lowered.lumaAt(outputSlotTime(slot.toLong(), RATE))
    lowered.chainFailure().shouldBeNull()
    return read
  }

  private suspend fun resolvedOf(
    composition: Composition,
    spec: ExportSpec,
  ): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, spec)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private fun pixelsOf(rect: NormalizedRect): PixelRect =
    layerRectOf(LayerPlacement(rect), WIPE_SIZE).inWholePixelsOf(WIPE_SIZE)

  private fun greyOf(colour: ArgbColor): Int = greyOf(colour.red, colour.green, colour.blue)

  private fun assertCode(
    read: Int,
    expected: Int,
    what: String,
  ) {
    withClue("$what read $read against $expected") { (abs(read - expected) <= RAW_TOLERANCE).shouldBeTrue() }
  }

  private fun Luma.assertEdges(
    rect: PixelRect,
    alone: Luma,
    inside: Int,
    what: String,
  ) {
    val middleX = (rect.left + rect.right) / 2
    val middleY = (rect.top + rect.bottom) / 2
    val drawn = listOf(rect.left to middleY, rect.right - 1 to middleY, middleX to rect.top, middleX to rect.bottom - 1)
    val beside =
      listOf(rect.left - 1 to middleY, rect.right to middleY, middleX to rect.top - 1, middleX to rect.bottom)
    drawn.forEach { (x, y) -> assertCode(this[x, y], inside, "$what inside the edge at ($x,$y)") }
    beside.forEach { (x, y) ->
      withClue("$what: the primary at ($x,$y) must differ from the layer") {
        abs(alone[x, y] - inside) shouldBeGreaterThan MIN_CONTRAST
      }
      assertCode(this[x, y], alone[x, y], "$what outside the edge at ($x,$y)")
    }
  }

  private fun Luma.assertMix(
    rect: PixelRect,
    alone: Luma,
    opaque: Luma,
    weight: Double,
    what: String,
  ) {
    val expected =
      Luma(width, height) { x, y ->
        if (x in rect.left until rect.right && y in rect.top until rect.bottom) {
          dissolvedCode(alone[x, y], opaque[x, y], weight)
        } else {
          alone[x, y]
        }
      }
    assertApart(expected, alone, RAW_TOLERANCE, "$what against the primary alone")
    assertApart(expected, opaque, RAW_TOLERANCE, "$what against the opaque layer")
    assertFrameNear(this, expected, RAW_TOLERANCE, what)
  }

  private companion object {
    const val RATE_FPS = 30
    const val FRAMES = 36
    const val MIDDLE_SLOT = 15
    const val BEFORE_SLOT = 3
    const val INSIDE_SLOT = 12
    const val AFTER_SLOT = 21
    const val LAST_PRIMARY_SLOT = 29
    const val HELD_SLOT = 40
    const val FADE_SLOT = 7
    const val BRIGHT = 140
    const val DARK = 15
    const val MIN_CONTRAST = 8
    const val RAW_TOLERANCE = 2
    const val READ_TOLERANCE = 4
    const val EDGE_MARGIN = 4
    const val HALF = 0.5f
    const val DIMMER = 0.6f
    const val BYTE_MAX = 255.0
    val RATE = FrameRate.of(RATE_FPS)
    val LAYER_START = 200.milliseconds
    val LAYER_LENGTH = 400.milliseconds
    val OUTLASTING_START = 600.milliseconds
    val FADE = 480.milliseconds
    val TALL = Size(90, 160)
    val EVEN = NormalizedRect(80f / 320, 36f / 180, 240f / 320, 144f / 180)
    val ODD = NormalizedRect(161f / 320, 91f / 180, 301f / 320, 171f / 180)
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val PANEL = ArgbColor(0xFFE0E0E0L)
    val TOP_PANEL = ArgbColor(0xFF303030L)
    val TRANSLUCENT = ArgbColor(0x80C8C8C8L)
    val FILL = ArgbColor(0xFF6040A0L)
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(RATE)
    val MAPPED = SPEC.withHdr(HdrMode.ToneMapToSdr)
  }
}
