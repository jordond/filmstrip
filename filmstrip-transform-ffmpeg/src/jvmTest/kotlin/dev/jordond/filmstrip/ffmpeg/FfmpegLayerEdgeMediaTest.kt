package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.RampFixture
import dev.jordond.filmstrip.ffmpeg.support.Yuv420Frame
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegLayerEdgeMediaTest {
  private val frames = FilterFrames()
  private val fixture = FfmpegExportFixture()
  private val spec = ExportSpec().withFrameRate(FrameRate.of(RATE))
  private val rows = MediaSource.ofPath(RampFixture.Rows.write(FRAME, RATE).absolutePath)
  private val columns = MediaSource.ofPath(RampFixture.Columns.write(FRAME, RATE).absolutePath)

  private class Edge(
    val transition: ResolvedTransition,
    val sense: LayerEdgeSense,
  ) {
    val middle: Int get() = (transition.slots.first + (transition.slots.last - transition.slots.first) / 4).toInt()

    val progress: Double
      get() = transitionProgressAt(middle.toLong(), transition.slots, transition.easing)
  }

  private fun pixelsOf(rect: NormalizedRect): PixelRect =
    layerRectOf(LayerPlacement(rect), FRAME).inWholePixelsOf(FRAME)

  private fun layered(
    rect: NormalizedRect,
    layer: MediaSource,
    under: MediaSource,
    sense: LayerEdgeSense?,
    kind: TransitionKind?,
  ): Composition =
    compositionOf {
      clip(under)
      track {
        placement(rect)
        clip(layer) {
          if (kind != null && sense == LayerEdgeSense.In) transitionIn(kind, EDGE)
          if (kind != null && sense == LayerEdgeSense.Out) transitionOut(kind, EDGE)
        }
      }
    }

  private suspend fun edgeOf(
    composition: Composition,
    sources: List<MediaSource>,
    sense: LayerEdgeSense,
  ): Edge {
    val lowered = fixture.plannedLowering(composition, spec, sources)
    val clip =
      lowered.export.composition
        .shouldNotBeNull()
        .tracks[1]
        .clips
        .first()
    val transition = (if (sense == LayerEdgeSense.In) clip.transitionIn else clip.transitionOut).shouldNotBeNull()
    return Edge(transition, sense)
  }

  private suspend fun at(
    composition: Composition,
    slot: Int,
  ): Yuv420Frame = frames.planesAt(composition, slot, spec)

  private fun Yuv420Frame.lumaIn(rect: PixelRect): List<Int> =
    (rect.top until rect.bottom).flatMap { y -> (rect.left until rect.right).map { x -> luma(x, y) } }

  private fun Yuv420Frame.assertOutside(
    rect: PixelRect,
    primary: Yuv420Frame,
  ) {
    (0 until FRAME.height step PROBE).forEach { y ->
      (0 until FRAME.width step PROBE).forEach { x ->
        if (x < rect.left || x >= rect.right || y < rect.top || y >= rect.bottom) {
          withClue("outside the rect at $x,$y") { luma(x, y) shouldBe primary.luma(x, y) }
        }
      }
    }
  }

  private suspend fun assertDissolve(
    rect: NormalizedRect,
    sense: LayerEdgeSense,
    layer: MediaSource = columns,
  ) {
    val pixels = pixelsOf(rect)
    val kind = TransitionKind.Dissolve
    val edge = edgeOf(layered(rect, layer, rows, sense, kind), listOf(rows, layer), sense)
    val primary = at(compositionOf { clip(rows) }, edge.middle)
    val opaque = at(layered(rect, layer, rows, null, null), edge.middle)
    val mixed = at(layered(rect, layer, rows, sense, kind), edge.middle)
    val weight = layerEdgeWeightOf(1.0, kind, sense, edge.progress)
    val under = primary.lumaIn(pixels)
    val over = opaque.lumaIn(pixels)
    mixed.lumaIn(pixels) shouldBe under.indices.map { dissolvedCode(under[it], over[it], weight) }
    mixed.assertOutside(pixels, primary)
  }

  @Test
  fun `a dissolve at a layer's in edge scales the layer's weight`() =
    runTest(timeout = TIMEOUT) { assertDissolve(WIDE, LayerEdgeSense.In) }

  @Test
  fun `a dissolve at a layer's out edge scales the layer's weight by the rest`() =
    runTest(timeout = TIMEOUT) { assertDissolve(WIDE, LayerEdgeSense.Out) }

  @Test
  fun `a dissolve at a solid layer's edge scales the layer's weight`() =
    runTest(timeout = TIMEOUT) {
      val solid = MediaSource.Solid(ArgbColor(0xFFFF0000.toInt()), SOLID_LENGTH)
      assertDissolve(WIDE, LayerEdgeSense.In, solid)
      assertDissolve(WIDE, LayerEdgeSense.Out, solid)
    }

  private class Case(
    val kind: TransitionKind,
    val from: TransitionEdge,
    val sense: LayerEdgeSense,
    val rect: NormalizedRect,
  )

  private fun cases(): List<Case> {
    val all = TransitionEdge.entries
    val moving = listOf<(TransitionEdge) -> TransitionKind>({ TransitionKind.Wipe(it) }, { TransitionKind.Slide(it) })
    return buildList {
      moving.forEach { make ->
        all.forEach { from ->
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

  @Test
  fun `a wipe, a slide and a push at a layer's edge land on the shared geometry`() =
    runTest(timeout = TIMEOUT) {
      cases().forEach { case ->
        val horizontal = case.from == TransitionEdge.Start || case.from == TransitionEdge.End
        val layer = if (horizontal) columns else rows
        val under = if (horizontal) rows else columns
        val pixels = pixelsOf(case.rect)
        val composition = layered(case.rect, layer, under, case.sense, case.kind)
        val edge = edgeOf(composition, listOf(rows, columns), case.sense)
        val primary = at(compositionOf { clip(under) }, edge.middle)
        val opaque = at(layered(case.rect, layer, under, null, null), edge.middle)
        val drawn = at(composition, edge.middle)
        val extent = if (horizontal) pixels.width else pixels.height
        val span = layerEdgeSpanOf(case.kind, case.from, case.sense, edge.progress, extent)
        val wipes = case.kind is TransitionKind.Wipe
        val shift = span.shift
        val label = "${case.kind::class.simpleName} from ${case.from} ${case.sense} at ${pixels.left}"
        var shown = 0
        var hidden = 0
        for (y in pixels.top until pixels.bottom) {
          for (x in pixels.left until pixels.right) {
            val along = if (horizontal) x - pixels.left else y - pixels.top
            val visible = along in span.start until span.end
            val expected =
              if (!visible) {
                primary.luma(x, y)
              } else if (wipes) {
                opaque.luma(x, y)
              } else if (horizontal) {
                opaque.luma(x - shift, y)
              } else {
                opaque.luma(x, y - shift)
              }
            withClue("$label at $x,$y") { drawn.luma(x, y) shouldBe expected }
            if (visible) shown++ else hidden++
          }
        }
        withClue("$label shows both sides") {
          (shown > 0 && hidden > 0) shouldBe true
        }
        drawn.assertOutside(pixels, primary)
      }
    }

  @Test
  fun `a fade through at a layer's edge reads its colour inside the rect only`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(WIDE)
      val kind =
        TransitionKind.FadeThrough(
          dev.jordond.filmstrip.color
            .ArgbColor(0xFFFF0000.toInt()),
        )
      val composition = layered(WIDE, columns, rows, LayerEdgeSense.In, kind)
      val primary = at(compositionOf { clip(rows) }, 1)
      val drawn = at(composition, 1)
      drawn.assertOutside(pixels, primary)
      val inside = drawn.lumaIn(pixels)
      val plain = primary.lumaIn(pixels)
      withClue("the rect differs from the primary") {
        inside.indices.count { abs(inside[it] - plain[it]) > 8 } shouldBeGreaterThan
          0
      }
    }

  @Test
  fun `a dissolve between two layer clips on a late layer mixes in its own slots`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(WIDE)

      fun layer(mixed: Boolean): Composition =
        compositionOf {
          clip(rows)
          track {
            start(LATE)
            placement(WIDE)
            clip(columns) { trim(0.milliseconds..<500.milliseconds) }
            clip(rows) {
              trim(0.milliseconds..<500.milliseconds)
              if (mixed) transitionIn(TransitionKind.Dissolve, 200.milliseconds)
            }
          }
        }

      val window =
        fixture
          .plannedLowering(layer(true), spec, listOf(rows, columns))
          .export.composition
          .shouldNotBeNull()
          .tracks[1]
          .clips[1]
          .transitionIn
          .shouldNotBeNull()
      val slot = ((window.slots.first + window.slots.last) / 2).toInt()
      val progress = transitionProgressAt(slot.toLong(), window.slots, window.easing)
      val before = at(layer(false), window.slots.first.toInt() - 1).lumaIn(pixels)
      val after = at(layer(false), window.slots.last.toInt() + 1).lumaIn(pixels)
      val mixed = at(layer(true), slot).lumaIn(pixels)
      val expected = before.indices.map { dissolvedCode(before[it], after[it], progress) }
      val worst = mixed.indices.maxOf { abs(mixed[it] - expected[it]) }
      withClue("worst=$worst p=$progress") { worst shouldBe 0 }
    }

  @Test
  fun `a looping layer draws its edge on the first pass only and shows whole on the next`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(WIDE)

      fun looping(kind: TransitionKind?): Composition =
        compositionOf {
          clip(rows)
          track {
            placement(WIDE)
            looping()
            clip(columns) {
              trim(0.milliseconds..<500.milliseconds)
              if (kind != null) transitionIn(kind, 200.milliseconds)
            }
          }
        }

      val whole = looping(null)
      val wiped = looping(TransitionKind.Wipe(TransitionEdge.Start))
      withClue("the first pass opens through the edge") {
        at(wiped, 1).lumaIn(pixels) shouldNotBe at(whole, 1).lumaIn(pixels)
      }
      withClue("the next pass shows the layer whole") {
        at(wiped, LATER_PASS_SLOT).lumaIn(pixels) shouldBe at(whole, LATER_PASS_SLOT).lumaIn(pixels)
      }
    }

  private companion object {
    const val LATER_PASS_SLOT = 19
    val LATE = 400.milliseconds
    const val RATE = 25
    const val PROBE = 7
    val EDGE = 480.milliseconds
    val SOLID_LENGTH = 1.seconds
    val FRAME = Size(320, 180)
    val EVEN = NormalizedRect(80f / 320, 45f / 180, 240f / 320, 135f / 180)
    val ODD = NormalizedRect(161f / 320, 91f / 180, 305f / 320, 172f / 180)
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
  }
}
