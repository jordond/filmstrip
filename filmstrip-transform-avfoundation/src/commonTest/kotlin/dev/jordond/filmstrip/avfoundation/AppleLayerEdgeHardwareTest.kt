package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.BRIGHT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.CORAL
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.EDGE
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.EDGE_MARGIN
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.EDGE_STEP
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.EVEN
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.Edge
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.FLAT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.FRAMES
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.HALF_GREY
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.MAX_ALPHA
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.MISSES_SHOWN
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.ODD
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.PAIR_SLOT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.PROBE
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.RAW_TOLERANCE
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.TIMEOUT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.WIDE
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.alone
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.assertCode
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.at
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.layered
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.pixelsOf
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.resolvedOf
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.under
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleLayerEdgeHardwareTest {
  private class Case(
    val kind: TransitionKind,
    val from: TransitionEdge,
    val sense: LayerEdgeSense,
    val rect: NormalizedRect,
  )

  private suspend fun edgeOf(
    composition: Composition,
    sense: LayerEdgeSense,
  ): Edge {
    val clips = resolvedOf(composition).tracks[1].clips
    val transition = if (sense == LayerEdgeSense.In) clips.first().transitionIn else clips.last().transitionOut
    return Edge(checkNotNull(transition) { "the layer has no $sense edge" }, sense)
  }

  @Test
  fun `a dissolve at a layer's in edge and out edge scales the layer's weight`() =
    runTest(timeout = TIMEOUT) {
      val over = patternClip(BRIGHT, "edge-bright", FRAMES)
      listOf(LayerEdgeSense.In to WIDE, LayerEdgeSense.Out to ODD).forEach { (sense, rect) ->
        val kind = TransitionKind.Dissolve
        val pixels = pixelsOf(rect)
        val edge = edgeOf(layered(rect, over, sense, kind), sense)
        val primary = at(alone(), edge.middle)
        val opaque = at(layered(rect, over, null, null), edge.middle)
        val mixed = at(layered(rect, over, sense, kind), edge.middle)

        mixed.assertMix(
          pixels,
          primary,
          opaque,
          layerEdgeWeightOf(1.0, kind, sense, edge.progress),
          "a dissolve $sense",
        )
      }
    }

  @Test
  fun `a wipe or a slide or a push at a layer's edge lands on the shared geometry`() =
    runTest(timeout = TIMEOUT) {
      val bright = patternClip(BRIGHT, "edge-bright", FRAMES)
      cases().forEach { case ->
        val pixels = pixelsOf(case.rect)
        val composition = layered(case.rect, bright, case.sense, case.kind)
        val edge = edgeOf(composition, case.sense)
        val primary = at(alone(), edge.middle)
        val opaque = at(layered(case.rect, bright, null, null), edge.middle)
        val drawn = at(composition, edge.middle)
        val horizontal = case.from == TransitionEdge.Start || case.from == TransitionEdge.End
        val extent = if (horizontal) pixels.width else pixels.height
        val span = layerEdgeSpanOf(case.kind, case.from, case.sense, edge.progress, extent)
        val wipes = case.kind is TransitionKind.Wipe
        val shift = span.shift
        val label = "${case.kind::class.simpleName} from ${case.from} ${case.sense} at ${pixels.left}"
        var shown = 0
        val misses = mutableListOf<String>()
        var hidden = 0
        for (y in pixels.top until pixels.bottom) {
          for (x in pixels.left until pixels.right) {
            val along = if (horizontal) x - pixels.left else y - pixels.top
            val visible = along in span.start until span.end
            val sourceX = if (horizontal) x - shift else x
            val sourceY = if (horizontal) y else y - shift
            val covered =
              visible && (wipes || abs(opaque[sourceX, sourceY] - primary[sourceX, sourceY]) > RAW_TOLERANCE)
            val expected =
              if (!visible || !covered) {
                primary[x, y]
              } else {
                opaque[sourceX, sourceY]
              }
            if (abs(drawn[x, y] - expected) > RAW_TOLERANCE) {
              misses += "($x,$y) read ${drawn[x, y]} not $expected primary ${primary[x, y]} opaque ${opaque[x, y]}"
            }
            if (visible) shown++ else hidden++
          }
        }
        withClue("$label: ${misses.take(MISSES_SHOWN)} of ${misses.size}") { misses.size shouldBe 0 }
        withClue("$label must show and hide pixels") {
          shown shouldBeGreaterThan 0
          hidden shouldBeGreaterThan 0
        }
        drawn.assertOutside(pixels, primary, label)
      }
    }

  @Test
  fun `a fade through at a layer's edge reads its colour inside the rect only`() =
    runTest(timeout = TIMEOUT) {
      val over = patternClip(BRIGHT, "edge-bright", FRAMES)
      val kind = TransitionKind.FadeThrough(CORAL)
      val pixels = pixelsOf(WIDE)
      val edge = edgeOf(layered(WIDE, over, LayerEdgeSense.In, kind), LayerEdgeSense.In)
      val primary = at(alone(), edge.middle)
      val opaque = at(layered(WIDE, over, null, null), edge.middle)
      val read = at(layered(WIDE, over, LayerEdgeSense.In, kind), edge.middle)
      val colour = greyOf(CORAL.red, CORAL.green, CORAL.blue)
      val expected =
        Luma(read.width, read.height) { x, y ->
          if (x in pixels.left until pixels.right && y in pixels.top until pixels.bottom) {
            dissolvedCode(colour, opaque[x, y], edge.progress)
          } else {
            primary[x, y]
          }
        }

      assertApart(expected, primary, RAW_TOLERANCE, "a fade through against the primary")
      assertFrameNear(read, expected, RAW_TOLERANCE, "a fade through at a layer's in edge")
    }

  @Test
  fun `a wipe at a translucent layer's edge keeps the layer's alpha`() =
    runTest(timeout = TIMEOUT) {
      val kind = TransitionKind.Wipe(TransitionEdge.Start)
      val pixels = pixelsOf(ODD)
      val primarySource = under()
      val composition =
        compositionOf {
          clip(primarySource) { trim(Duration.ZERO, 1.seconds) }
          track {
            placement(ODD)
            solid(HALF_GREY, 1.seconds) { transitionIn(kind, EDGE) }
          }
        }
      val edge = edgeOf(composition, LayerEdgeSense.In)
      val geometry = layerEdgeSpanOf(kind, TransitionEdge.Start, LayerEdgeSense.In, edge.progress, pixels.width).length
      val primary = at(alone(), edge.middle)
      val read = at(composition, edge.middle)
      val colour = greyOf(HALF_GREY.red, HALF_GREY.green, HALF_GREY.blue)
      val y = (pixels.top + pixels.bottom) / 2
      val inside = pixels.left + geometry / 2
      val beyond = pixels.left + geometry + (pixels.width - geometry) / 2

      geometry shouldBeGreaterThan 2
      assertCode(read[inside, y], dissolvedCode(primary[inside, y], colour, HALF_GREY.alpha / MAX_ALPHA), "revealed")
      assertCode(read[beyond, y], primary[beyond, y], "hidden")
    }

  @Test
  fun `a picture layer on an odd rect leaves no blended pixel at its edge`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(ODD)
      val flat = ImageSource.ofPath(rampPhotoFixture("filmstrip-apple-layer-odd-flat", WIPE_SIZE, FLAT, FLAT))
      val primary = under()
      val composition =
        compositionOf {
          clip(primary) { trim(Duration.ZERO, 1.seconds) }
          track {
            placement(ODD)
            image(flat, 1.seconds)
          }
        }
      val read = at(composition, PAIR_SLOT)
      val alone = at(alone(), PAIR_SLOT)
      val middleX = (pixels.left + pixels.right) / 2
      val middleY = (pixels.top + pixels.bottom) / 2
      val shown = read[middleX, middleY]

      withClue("the picture at $shown has to differ from the primary at ${alone[middleX, middleY]}") {
        (abs(shown - alone[middleX, middleY]) > 2 * RAW_TOLERANCE).shouldBeTrue()
      }
      val xs = (pixels.left + EDGE_MARGIN until pixels.right - EDGE_MARGIN step EDGE_STEP).toList()
      val ys = (pixels.top + EDGE_MARGIN until pixels.bottom - EDGE_MARGIN step EDGE_STEP).toList()
      val along =
        xs.flatMap { x -> listOf(pixels.top - 1, pixels.top, pixels.bottom - 1, pixels.bottom).map { x to it } } +
          ys.flatMap { y -> listOf(pixels.left - 1, pixels.left, pixels.right - 1, pixels.right).map { it to y } }
      along.forEach { (x, y) ->
        val whole = abs(read[x, y] - shown) <= RAW_TOLERANCE || abs(read[x, y] - alone[x, y]) <= RAW_TOLERANCE
        withClue("the edge pixel at ($x,$y) read ${read[x, y]} between $shown and ${alone[x, y]}") {
          whole.shouldBeTrue()
        }
      }
    }

  private fun cases(): List<Case> {
    val moving = listOf<(TransitionEdge) -> TransitionKind>({ TransitionKind.Wipe(it) }, { TransitionKind.Slide(it) })
    return buildList {
      moving.forEach { make ->
        TransitionEdge.entries.forEach { from ->
          add(Case(make(from), from, LayerEdgeSense.In, EVEN))
          add(Case(make(from), from, LayerEdgeSense.Out, ODD))
        }
      }
      listOf(TransitionEdge.Start, TransitionEdge.Bottom).forEach { from ->
        add(Case(TransitionKind.Push(from), from, LayerEdgeSense.In, ODD))
        add(Case(TransitionKind.Push(from), from, LayerEdgeSense.Out, EVEN))
      }
    }
  }

  private fun Luma.assertOutside(
    rect: PixelRect,
    primary: Luma,
    what: String,
  ) {
    for (y in 0 until height step PROBE) {
      for (x in 0 until width step PROBE) {
        if (x < rect.left || x >= rect.right || y < rect.top || y >= rect.bottom) {
          assertCode(this[x, y], primary[x, y], "$what outside the rect at ($x,$y)")
        }
      }
    }
  }

  private fun Luma.assertMix(
    rect: PixelRect,
    primary: Luma,
    opaque: Luma,
    weight: Double,
    what: String,
  ) {
    val expected =
      Luma(width, height) { x, y ->
        if (x in rect.left until rect.right && y in rect.top until rect.bottom) {
          dissolvedCode(primary[x, y], opaque[x, y], weight)
        } else {
          primary[x, y]
        }
      }
    assertApart(expected, primary, RAW_TOLERANCE, "$what against the primary")
    assertApart(expected, opaque, RAW_TOLERANCE, "$what against the opaque layer")
    assertFrameNear(this, expected, RAW_TOLERANCE, what)
  }
}
