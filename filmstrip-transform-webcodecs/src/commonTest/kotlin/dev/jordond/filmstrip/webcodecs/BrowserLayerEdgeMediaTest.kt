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
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.spatial.Vignette
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.webcodecs.internal.BrowserPipeline
import dev.jordond.filmstrip.webcodecs.internal.FrameStream
import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.failure.CodecSite
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalFilmstripApi::class)
class BrowserLayerEdgeMediaTest {
  @Test
  fun aDissolveAtALayersEdgeScalesItsWeightIn() =
    runTest {
      val composition = layered(Clip(panel()).withTransitionIn(Transition(TransitionKind.Dissolve, EDGE)), WIDE)
      val edge = edgeOf(composition) { it.transitionIn }
      val slot = quarterOf(edge)
      val weight = layerEdgeWeightOf(1.0, TransitionKind.Dissolve, LayerEdgeSense.In, progressAt(edge, slot))
      val frame = framesOf(composition)[slot.toInt()]

      withClue("an in edge at slot $slot weight $weight") {
        frame.pixel(CENTRE, CENTRE).isNear(dissolvedRgb(UNDER, OVER, weight), ENCODE) shouldBe true
      }
      frame.pixel(1, 1).isNear(UNDER, ENCODE) shouldBe true
    }

  @Test
  fun aDissolveAtALayersEdgeMixesTheGradedPicturesUnderAnUnderFillEffect() =
    runTest {
      val vignette = listOf<EffectSpec>(Vignette(intensity = 0.5f, radius = 0.1f, softness = 0.1f))
      val clip = Clip(panel()).withTransitionIn(Transition(TransitionKind.Dissolve, EDGE))
      val composition = layered(clip, WIDE).withEffects(vignette)
      val steady = layered(Clip(panel()), WIDE).withEffects(vignette)
      val bare =
        Composition(tracks = listOf(Track(listOf(Clip(primary())))), effects = vignette, audio = AudioSpec.Remove)
      renderOf(composition, SPEC)
        .layers
        .first()
        .clips
        .first()
        .passesUnderFill
        .isNotEmpty() shouldBe true
      val edge = edgeOf(composition) { it.transitionIn }
      val slot = quarterOf(edge)
      val weight = layerEdgeWeightOf(1.0, TransitionKind.Dissolve, LayerEdgeSense.In, progressAt(edge, slot))
      val pixels = scissorOf(composition)
      val x = pixels.left + PROBE_INSET
      val y = pixels.top + PROBE_INSET
      val gradedOver = framesOf(steady)[slot.toInt()].pixel(x, y)
      val gradedUnder = framesOf(bare)[slot.toInt()].pixel(x, y)
      withClue("the effect has to change the codes at $x, $y for the case to mean anything") {
        gradedOver.isNear(OVER, 2 * ENCODE) shouldBe false
      }

      val read = framesOf(composition)[slot.toInt()].pixel(x, y)
      withClue("an in edge at slot $slot weight $weight at $x, $y") {
        read.isNear(dissolvedRgb(gradedUnder, gradedOver, weight), ENCODE) shouldBe true
      }
    }

  @Test
  fun aDissolveAtALayersEdgeScalesItsWeightOut() =
    runTest {
      val composition = layered(Clip(panel()).withTransitionOut(Transition(TransitionKind.Dissolve, EDGE)), WIDE)
      val edge = edgeOf(composition) { it.transitionOut }
      val slot = quarterOf(edge)
      val weight = layerEdgeWeightOf(1.0, TransitionKind.Dissolve, LayerEdgeSense.Out, progressAt(edge, slot))
      val frame = framesOf(composition)[slot.toInt()]

      withClue("an out edge at slot $slot weight $weight") {
        frame.pixel(CENTRE, CENTRE).isNear(dissolvedRgb(UNDER, OVER, weight), ENCODE) shouldBe true
      }
    }

  @Test
  fun aWipeASlideAndAPushLandOnTheSharedGeometryOnAnEvenRect() = runTest(timeout = CUTS_TIMEOUT) { assertCuts(WIDE) }

  @Test
  fun aWipeASlideAndAPushLandOnTheSharedGeometryOnAnOddRect() = runTest(timeout = CUTS_TIMEOUT) { assertCuts(ODD) }

  @Test
  fun aFadeThroughAtALayersEdgeReadsItsColourInsideTheRectOnly() =
    runTest {
      val kind = TransitionKind.FadeThrough(CORAL)
      val composition = layered(Clip(panel()).withTransitionIn(Transition(kind, EDGE)), WIDE)
      val edge = edgeOf(composition) { it.transitionIn }
      val slot = quarterOf(edge)
      val frame = framesOf(composition)[slot.toInt()]
      val expected = dissolvedRgb(rgbOf(CORAL.argb), OVER, progressAt(edge, slot))

      frame.pixel(CENTRE, CENTRE).isNear(expected, ENCODE) shouldBe true
      frame.pixel(1, 1).isNear(UNDER, ENCODE) shouldBe true
    }

  @Test
  fun aDissolveBetweenTwoLayerClipsMixesInsideTheRect() =
    runTest {
      val first = Clip(panel(PAIR_FRAMES))
      val second = Clip(panel(PAIR_FRAMES, TOP)).withTransitionIn(Transition(TransitionKind.Dissolve, EDGE))
      val composition = layered(listOf(first, second), WIDE)
      val edge = edgeOf(composition) { it.transitionIn }
      val slot = quarterOf(edge)
      val frame = framesOf(composition)[slot.toInt()]

      withClue("the pair at slot $slot") {
        frame.pixel(CENTRE, CENTRE).isNear(dissolvedRgb(OVER, TOP, progressAt(edge, slot)), ENCODE) shouldBe true
      }
      frame.pixel(1, 1).isNear(UNDER, ENCODE) shouldBe true
    }

  @Test
  fun aLoopingLayerReadsEachPassOfItsClips() =
    runTest {
      val clips = listOf(Clip(panel(LOOP_FRAMES)), Clip(panel(LOOP_FRAMES, TOP)))
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(primary()))),
              Track(clips, looping = true, placement = LayerPlacement(WIDE)),
            ),
          audio = AudioSpec.Remove,
        )
      val frames = framesOf(composition)

      listOf(1 to OVER, 5 to TOP, 9 to OVER, 13 to TOP, 17 to OVER).forEach { (slot, colour) ->
        withClue("pass slot $slot") { frames[slot].pixel(CENTRE, CENTRE).isNear(colour, ENCODE) shouldBe true }
      }
    }

  @Test
  fun aLayerEdgeBetweenTwoClipsHoldsOneMoreStreamForItsDuration() =
    runTest {
      val first = Clip(panel(PAIR_FRAMES))
      val second = Clip(panel(PAIR_FRAMES, TOP)).withTransitionIn(Transition(TransitionKind.Dissolve, EDGE))
      val composition = layered(listOf(first, second), WIDE)
      val render = renderOf(composition, SPEC)
      val streams = CountedStreams()
      val sources = SourceCache()
      try {
        BrowserPipeline(render, sources) { streams.open() }.run { _, _ -> }
      } finally {
        sources.close()
      }

      streams.opened shouldBe 3
      streams.peak shouldBe 3
      streams.live shouldBe 0
    }

  private suspend fun assertCuts(rect: NormalizedRect) {
    for (from in TransitionEdge.entries) {
      for (build in KINDS) {
        for (sense in LayerEdgeSense.entries) assertCut(rect, build(from), from, sense)
      }
    }
  }

  private suspend fun assertCut(
    rect: NormalizedRect,
    kind: TransitionKind,
    from: TransitionEdge,
    sense: LayerEdgeSense,
  ) {
    val clip =
      if (sense == LayerEdgeSense.In) {
        Clip(panel()).withTransitionIn(Transition(kind, EDGE))
      } else {
        Clip(panel()).withTransitionOut(Transition(kind, EDGE))
      }
    val composition = layered(clip, rect)
    val edge = edgeOf(composition) { if (sense == LayerEdgeSense.In) it.transitionIn else it.transitionOut }
    val slot = quarterOf(edge)
    val pixels = scissorOf(composition)
    val across = from == TransitionEdge.Start || from == TransitionEdge.End
    val extent = if (across) pixels.width else pixels.height
    val span = layerEdgeSpanOf(kind, from, sense, progressAt(edge, slot), extent)
    val length = span.length
    val start = span.start
    val frame = framesOf(composition)[slot.toInt()]
    val label = "$kind from $from $sense at slot $slot on $pixels"
    val origin = if (across) pixels.left else pixels.top
    val middle = if (across) (pixels.top + pixels.bottom) / 2 else (pixels.left + pixels.right) / 2

    length shouldBeGreaterThan 2 * MARGIN
    (extent - length) shouldBeGreaterThan 2 * MARGIN
    val read = { along: Int ->
      if (across) frame.pixel(origin + along, middle) else frame.pixel(middle, origin + along)
    }
    listOf(start + MARGIN, start + length - 1 - MARGIN).forEach { along ->
      withClue("$label, shown at $along") { read(along).isNear(OVER, CUT_TOLERANCE) shouldBe true }
    }
    (0 until extent)
      .filter { it < start - MARGIN || it >= start + length + MARGIN }
      .forEach { along -> withClue("$label, cut at $along") { read(along).isNear(UNDER, CUT_TOLERANCE) shouldBe true } }
  }

  private suspend fun primary(): MediaSource =
    MediaSource.ofBytes(makeClip(SIDE, SIDE, PRIMARY_FRAMES, RATE) { _, _ -> UNDER })

  private suspend fun panel(
    frames: Int = PRIMARY_FRAMES,
    colour: Rgb = OVER,
  ): MediaSource = MediaSource.ofBytes(makeClip(SIDE, SIDE, frames, RATE) { _, _ -> colour })

  private suspend fun layered(
    clip: Clip,
    rect: NormalizedRect,
  ): Composition = layered(listOf(clip), rect)

  private suspend fun layered(
    clips: List<Clip>,
    rect: NormalizedRect,
  ): Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(primary()))), Track(clips, placement = LayerPlacement(rect))),
      audio = AudioSpec.Remove,
    )

  private suspend fun edgeOf(
    composition: Composition,
    pick: (RenderedClip) -> ResolvedTransition?,
  ): ResolvedTransition {
    val clips = renderOf(composition, SPEC).layers.first().clips
    return checkNotNull(clips.firstNotNullOfOrNull(pick)) { "the layer has no edge" }
  }

  private fun quarterOf(edge: ResolvedTransition): Long =
    edge.slots.first + (edge.slots.last - edge.slots.first) * 3 / 8

  private fun progressAt(
    edge: ResolvedTransition,
    slot: Long,
  ): Double = transitionProgressAt(slot, edge.slots, edge.easing)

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
    const val PROBE_INSET = 4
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
    val CORAL = ArgbColor(0xFFFF7F50.toInt())
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val ODD = NormalizedRect(17f / 64, 19f / 64, 47f / 64, 49f / 64)
    val EDGE = 400.milliseconds
    val CUTS_TIMEOUT = 5.minutes
    val KINDS =
      listOf<(TransitionEdge) -> TransitionKind>(
        { TransitionKind.Wipe(it) },
        { TransitionKind.Slide(it) },
        { TransitionKind.Push(it) },
      )
    const val SIDE = 64
    const val PRIMARY_FRAMES = 20
    const val PAIR_FRAMES = 14
    const val LOOP_FRAMES = 4
    const val CENTRE = 32
    const val ENCODE = 4
    const val MARGIN = 4
    const val CUT_TOLERANCE = 10
    const val HALF_PIXEL = 0.5
  }
}
