@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.diagnostics.CodecRole
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.regionAt
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.webcodecs.internal.BrowserPipeline
import dev.jordond.filmstrip.webcodecs.internal.FrameStream
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.failure.CodecSite
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class BrowserLayerExportMediaTest {
  @Test
  fun aLayersEdgesLandOnTheSharedWholePixelsAtAnEvenAndAnOddOffset() =
    runTest {
      val primary = primary()
      listOf(EVEN to "even", ODD to "odd").forEach { (rect, parity) ->
        val composition = layered(primary, LayerPlacement(rect), panel())
        val pixels = scissorOf(composition)
        pixels shouldBe layerRectOf(LayerPlacement(rect), FRAME).inWholePixelsOf(FRAME)
        withClue("the $parity rect's origin") { (pixels.left % 2 == 1) shouldBe (parity == "odd") }
        framesOf(composition)[MIDDLE_SLOT].assertEdges(pixels, OVER, UNDER, "the $parity rect")
      }
    }

  @Test
  fun aTranslucentLayerMixesTheSharedCodeAtAHalfAndAThird() =
    runTest {
      val primary = primary()
      val panel = panel()
      listOf(0.5f, 1f / 3).forEach { opacity ->
        val composition = layered(primary, LayerPlacement(WIDE, opacity), panel)
        val read = framesOf(composition)[MIDDLE_SLOT].pixel(CENTRE, CENTRE)
        val expected = dissolvedRgb(UNDER, OVER, layerWeightOf(opacity))
        withClue("opacity $opacity read $read where the shared mix is $expected") {
          read.isNear(expected, ENCODE) shouldBe true
        }
      }
    }

  @Test
  fun theSlotsBeforeAndAfterALayerReadThePrimaryAlone() =
    runTest {
      val composition = layered(primary(), LayerPlacement(WIDE), panel(LAYER_FRAMES), start = LAYER_START)
      val frames = framesOf(composition)

      withClue("before the layer") { frames[BEFORE_SLOT].pixel(CENTRE, CENTRE).isNear(UNDER, ENCODE) shouldBe true }
      withClue("inside the layer") { frames[INSIDE_SLOT].pixel(CENTRE, CENTRE).isNear(OVER, ENCODE) shouldBe true }
      withClue("after the layer") { frames[AFTER_SLOT].pixel(CENTRE, CENTRE).isNear(UNDER, ENCODE) shouldBe true }
    }

  @Test
  fun aLayerOutlastingThePrimaryMovesOnOverItsHeldLastFrame() =
    runTest {
      val moving = MediaSource.ofBytes(makeClip(SIDE, SIDE, LONG_FRAMES, RATE) { index, _ -> movingColour(index) })
      val composition = layered(primary(), LayerPlacement(WIDE), moving)
      val frames = framesOf(composition)

      frames.size shouldBe LONG_FRAMES
      listOf(HELD_SLOT, HELD_SLOT + 2).forEach { slot ->
        withClue("the layer at held slot $slot") {
          frames[slot].pixel(CENTRE, CENTRE).isNear(movingColour(slot), ENCODE) shouldBe true
        }
        withClue("the held primary at slot $slot") { frames[slot].pixel(1, 1).isNear(UNDER, ENCODE) shouldBe true }
      }
    }

  @Test
  fun aPanOnALayerMovesOnThroughThePrimarysHeldTail() =
    runTest {
      val ramp =
        MediaSource.ofBytes(
          makePixelClip(SIDE, SIDE, LONG_FRAMES, RATE) { _, x, _ -> levelAt((x + HALF_PIXEL) / SIDE) },
        )
      val pan = KenBurns(PAN_FROM, PAN_TO, Easing.Linear)
      val layer = Track(listOf(Clip(ramp, effects = listOf(pan))), placement = LayerPlacement(WIDE))
      val composition = Composition(tracks = listOf(Track(listOf(Clip(primary()))), layer), audio = AudioSpec.Remove)
      val frames = framesOf(composition)

      val span = TimeRange(Duration.ZERO, outputSlotTime(LONG_FRAMES.toLong(), RATE))
      listOf(HELD_SLOT, HELD_SLOT + 4).forEach { slot ->
        val region = pan.regionAt(outputSlotTime(slot.toLong(), RATE), span)
        val expected = levelAt(region.left + region.width / 2.0)
        val read = frames[slot].pixel(CENTRE, CENTRE)
        withClue("held slot $slot read $read, and the pan is at $expected") {
          read.isNear(expected, PAN_TOLERANCE) shouldBe true
        }
      }
    }

  @Test
  fun aLayerDrawsInThePrimarysLeadAndMovesOnToItsSecondClip() =
    runTest {
      val layer =
        Track(
          listOf(Clip(panel(LAYER_FRAMES)), Clip(panel(LAYER_FRAMES, TOP))),
          placement = LayerPlacement(WIDE),
        )
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(primary())), start = LAYER_START), layer),
          audio = AudioSpec.Remove,
        )
      val frames = framesOf(composition)

      withClue("the first clip in the lead") {
        frames[LEAD_SLOT].pixel(CENTRE, CENTRE).isNear(OVER, ENCODE) shouldBe
          true
      }
      withClue("the second clip") { frames[SECOND_CLIP_SLOT].pixel(CENTRE, CENTRE).isNear(TOP, ENCODE) shouldBe true }
      withClue("after the layer") { frames[AFTER_BOTH_SLOT].pixel(CENTRE, CENTRE).isNear(UNDER, ENCODE) shouldBe true }
    }

  @Test
  fun twoLayersOverlapInListOrder() =
    runTest {
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(primary()))),
              Track(listOf(Clip(panel())), placement = LayerPlacement(WIDE)),
              Track(listOf(Clip(panel(colour = TOP))), placement = LayerPlacement(NARROW)),
            ),
          audio = AudioSpec.Remove,
        )
      val frame = framesOf(composition)[MIDDLE_SLOT]

      withClue("the overlap") { frame.pixel(CENTRE + 4, CENTRE).isNear(TOP, ENCODE) shouldBe true }
      withClue(
        "the first layer beside the second",
      ) { frame.pixel(WIDE_ONLY, CENTRE).isNear(OVER, ENCODE) shouldBe true }
    }

  @Test
  fun aCompositionColourEffectReachesTheLayer() =
    runTest {
      val dimmer = Brightness(DIMMER)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(primary()))),
              Track(listOf(Clip(panel())), placement = LayerPlacement(EVEN)),
            ),
          effects = listOf(dimmer),
          audio = AudioSpec.Remove,
        )

      framesOf(composition)[MIDDLE_SLOT]
        .assertEdges(scissorOf(composition), OVER.graded(dimmer), UNDER.graded(dimmer), "the dimmed layer")
    }

  @Test
  fun aLayerOverAPrimaryFadingInFromTheFillStaysUnfaded() =
    runTest {
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(primary()).withTransitionIn(Transition(TransitionKind.Dissolve, FADE)))),
              Track(listOf(Clip(panel())), placement = LayerPlacement(EVEN)),
            ),
          audio = AudioSpec.Remove,
          fill = Fill.Solid(FILL),
        )
      val edge =
        renderOf(composition, SPEC)
          .clips
          .first()
          .transitionIn
          .shouldNotBeNull()
      val slot = (edge.slots.first + edge.slots.last) / 2
      val faded = dissolvedRgb(rgbOf(FILL.argb), UNDER, transitionProgressAt(slot, edge.slots, edge.easing))

      framesOf(composition)[slot.toInt()].assertEdges(scissorOf(composition), OVER, faded, "the fade's middle")
    }

  @Test
  fun aLayerAtOpacityZeroStaysLaidAndOpensNoStream() =
    runTest {
      val composition = layered(primary(), LayerPlacement(WIDE, 0f), primary())
      val render = renderOf(composition, SPEC)
      val streams = CountedStreams()
      val sources = SourceCache()
      try {
        BrowserPipeline(render, sources) { streams.open() }.run { _, _ -> }
      } finally {
        sources.close()
      }

      render.layers.single().weight shouldBe 0f
      streams.opened shouldBe 1
    }

  @Test
  fun oneLayerOpensTwoStreamsAndClosesThemBoth() =
    runTest {
      val composition = layered(primary(), LayerPlacement(WIDE), primary())
      val render = renderOf(composition, SPEC)
      val streams = CountedStreams()
      val sources = SourceCache()
      val result =
        try {
          BrowserPipeline(render, sources) { streams.open() }.run { _, _ -> }
        } finally {
          sources.close()
        }

      streams.opened shouldBe 2
      streams.peak shouldBe 2
      streams.live shouldBe 0
      result.encodedFrames shouldBe render.estimatedFrames
    }

  private suspend fun primary(): MediaSource =
    MediaSource.ofBytes(makeClip(SIDE, SIDE, PRIMARY_FRAMES, RATE) { _, _ -> UNDER })

  private suspend fun panel(
    frames: Int = PRIMARY_FRAMES,
    colour: Rgb = OVER,
  ): MediaSource = MediaSource.ofBytes(makeClip(SIDE, SIDE, frames, RATE) { _, _ -> colour })

  private fun layered(
    primary: MediaSource,
    placement: LayerPlacement,
    layer: MediaSource,
    start: Duration = Duration.ZERO,
  ): Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(primary))), Track(listOf(Clip(layer)), start = start, placement = placement)),
      audio = AudioSpec.Remove,
    )

  private suspend fun scissorOf(composition: Composition): PixelRect =
    renderOf(composition, SPEC)
      .layers
      .first()
      .scissor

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
    val drawn =
      listOf(
        rect.left + FRINGE to middleY,
        rect.right - 1 - FRINGE to middleY,
        middleX to rect.top + FRINGE,
        middleX to rect.bottom - 1 - FRINGE,
      )
    val beside =
      listOf(
        rect.left - 1 - FRINGE to middleY,
        rect.right + FRINGE to middleY,
        middleX to rect.top - 1 - FRINGE,
        middleX to rect.bottom + FRINGE,
      )
    drawn.forEach { (x, y) ->
      val read = pixel(x, y)
      withClue("$clue inside at $x, $y read $read") { read.isNear(inside, ENCODE) shouldBe true }
    }
    beside.forEach { (x, y) ->
      val read = pixel(x, y)
      withClue("$clue outside at $x, $y read $read") { read.isNear(outside, ENCODE) shouldBe true }
    }
    withClue("the fixture's two sides differ") { inside.isNear(outside, 2 * ENCODE) shouldBe false }
  }

  private class CountedStreams {
    var opened = 0
    var live = 0
    var peak = 0

    fun open(): FrameStream {
      opened++
      live++
      peak = maxOf(peak, live)
      var index = 0
      return FrameStream(
        stubIterator(
          next = { resolvedStep(false, greyFrame(index++, SIDE, SIDE, RATE)) },
          close = {
            live--
            resolvedStep(true, null)
          },
        ),
        CodecSite(CodecRole.Decoder, "avc1.420028"),
      ) { it.close() }
    }
  }

  private companion object {
    val RATE = FrameRate.of(25)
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
    val FILL = ArgbColor(0xFF6040A0.toInt())
    val EVEN = NormalizedRect(16f / 64, 16f / 64, 48f / 64, 48f / 64)
    val ODD = NormalizedRect(17f / 64, 19f / 64, 47f / 64, 49f / 64)
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val NARROW = NormalizedRect(0.5f, 0.375f, 0.75f, 0.625f)
    val PAN_FROM = NormalizedRect(0f, 0f, 0.2f, 1f)
    val PAN_TO = NormalizedRect(0.8f, 0f, 1f, 1f)
    val FRAME = Size(SIDE, SIDE)
    val LAYER_START = 200.milliseconds
    val FADE = 400.milliseconds
    const val SIDE = 64
    const val PRIMARY_FRAMES = 20
    const val LAYER_FRAMES = 8
    const val LONG_FRAMES = 30
    const val MIDDLE_SLOT = 10
    const val BEFORE_SLOT = 3
    const val INSIDE_SLOT = 8
    const val AFTER_SLOT = 15
    const val HELD_SLOT = 24
    const val LEAD_SLOT = 2
    const val SECOND_CLIP_SLOT = 11
    const val AFTER_BOTH_SLOT = 19
    const val CENTRE = 32
    const val WIDE_ONLY = 24
    const val FRINGE = 1
    const val ENCODE = 4
    const val PAN_TOLERANCE = 8
    const val MAX_LEVEL = 255
    const val DIMMER = 0.6f
    const val HALF_PIXEL = 0.5

    fun movingColour(index: Int): Rgb = Rgb(220 - 6 * index, 40 + 6 * index, 90)

    fun levelAt(x: Double): Rgb {
      val level = (x.coerceIn(0.0, 1.0) * MAX_LEVEL).roundToInt()
      return Rgb(level, level, level)
    }
  }
}
