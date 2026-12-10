package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.export.AvDriver
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.chainedProber
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.negotiation.LayerAsk
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThan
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
class AppleLayerHdrHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a PQ layer at a half and a third mixes in display light`() =
    runTest(timeout = TIMEOUT) { assertLayerMixesInLight(HdrTransfer.Pq) }

  @Test
  fun `an HLG layer at a half and a third mixes in display light`() =
    runTest(timeout = TIMEOUT) { assertLayerMixesInLight(HdrTransfer.Hlg) }

  @Test
  fun `a translucent solid layer on PQ mixes by its alpha and the layer's opacity`() =
    runTest(timeout = TIMEOUT) { assertTranslucentSolidMixesInLight(HdrTransfer.Pq) }

  @Test
  fun `a translucent solid layer on HLG mixes by its alpha and the layer's opacity`() =
    runTest(timeout = TIMEOUT) { assertTranslucentSolidMixesInLight(HdrTransfer.Hlg) }

  @Test
  fun `a dissolve at a PQ layer's edge scales the weight in light`() =
    runTest(timeout = TIMEOUT) { assertEdgeDissolvesInLight(HdrTransfer.Pq) }

  @Test
  fun `a dissolve at an HLG layer's edge scales the weight in light`() =
    runTest(timeout = TIMEOUT) { assertEdgeDissolvesInLight(HdrTransfer.Hlg) }

  @Test
  fun `a wipe at a PQ layer's edge cuts the layer on the light path`() =
    runTest(timeout = TIMEOUT) { assertEdgeWipes(HdrTransfer.Pq) }

  @Test
  fun `a wipe at an HLG layer's edge cuts the layer on the light path`() =
    runTest(timeout = TIMEOUT) { assertEdgeWipes(HdrTransfer.Hlg) }

  @Test
  fun `a slide at a PQ layer's edge moves the layer on the light path`() =
    runTest(timeout = TIMEOUT) { assertEdgeMoves(HdrTransfer.Pq, TransitionKind.Slide(TransitionEdge.Start)) }

  @Test
  fun `a slide at an HLG layer's edge moves the layer on the light path`() =
    runTest(timeout = TIMEOUT) { assertEdgeMoves(HdrTransfer.Hlg, TransitionKind.Slide(TransitionEdge.Top)) }

  @Test
  fun `a push at a PQ layer's edge moves the layer on the light path`() =
    runTest(timeout = TIMEOUT) { assertEdgeMoves(HdrTransfer.Pq, TransitionKind.Push(TransitionEdge.End)) }

  @Test
  fun `a push at an HLG layer's edge moves the layer on the light path`() =
    runTest(timeout = TIMEOUT) { assertEdgeMoves(HdrTransfer.Hlg, TransitionKind.Push(TransitionEdge.Bottom)) }

  @Test
  fun `a layer on a kept hdr grade takes the light kernel limit`() {
    var asked = 0
    val registry = ComponentRegistry.Builder().build()
    val driver =
      AvDriver(
        chainedProber(registry),
        registry,
        lightMixLimit = {
          asked++
          KERNEL_LIMIT
        },
      )

    driver.layerLimit(LayerAsk(HdrTransfer.Pq)) shouldBe KERNEL_LIMIT
    driver.layerLimit(LayerAsk(HdrTransfer.Hlg)) shouldBe KERNEL_LIMIT
    driver.layerLimit(LayerAsk(null)).shouldBeNull()
    asked shouldBe 2
  }

  private suspend fun assertLayerMixesInLight(transfer: HdrTransfer) {
    val source = MediaSource.ofPath(hdrFixture(transfer))
    withExport(compositionOf { clip(source) { trim(Duration.ZERO, 1.seconds) } }, "$transfer-alone") { alone ->
      withExport(layered(source, source, 1f), "$transfer-opaque") { opaque ->
        listOf(HALF, THIRD).forEach { opacity ->
          withExport(layered(source, source, opacity), "$transfer-$opacity") { mixed ->
            val inside = alone.patch(SLOT, INSIDE)
            val layer = opaque.patch(SLOT, INSIDE)
            val expected = lightMix(inside, layer, layerWeightOf(opacity), transfer)

            assertApart(expected, signalMix(inside, layer, layerWeightOf(opacity)), "opacity $opacity on $transfer")
            assertNear(meanOf(mixed.patch(SLOT, INSIDE)), expected, "$transfer layer at opacity $opacity")
            assertNear(
              meanOf(mixed.patch(SLOT, OUTSIDE)),
              meanOf(alone.patch(SLOT, OUTSIDE)),
              "$transfer outside the rect at opacity $opacity",
            )
          }
        }
      }
    }
  }

  private suspend fun assertTranslucentSolidMixesInLight(transfer: HdrTransfer) {
    val source = MediaSource.ofPath(hdrFixture(transfer))
    val solidCodes = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(TRANSLUCENT)))
    val composition =
      compositionOf {
        clip(source) { trim(Duration.ZERO, 1.seconds) }
        track {
          placement(LayerPlacement(WIDE, HALF))
          solid(TRANSLUCENT, 1.seconds)
        }
      }

    withExport(compositionOf { clip(source) { trim(Duration.ZERO, 1.seconds) } }, "$transfer-solid-alone") { alone ->
      withExport(composition, "$transfer-solid") { mixed ->
        val inside = alone.patch(SLOT, INSIDE)
        val weight = layerWeightOf(HALF, TRANSLUCENT.alpha / BYTE_MAX)
        val expected = lightMix(inside, inside.map { solidCodes }, weight, transfer)

        assertApart(expected, signalMix(inside, inside.map { solidCodes }, weight), "a solid on $transfer")
        assertNear(meanOf(mixed.patch(SLOT, INSIDE)), expected, "$transfer translucent solid layer")
      }
    }
  }

  private suspend fun assertEdgeDissolvesInLight(transfer: HdrTransfer) {
    val source = MediaSource.ofPath(hdrFixture(transfer))
    val composition = edged(source, TransitionKind.Dissolve)
    val edge = edgeOf(composition)

    withExport(compositionOf { clip(source) { trim(Duration.ZERO, 1.seconds) } }, "$transfer-edge-alone") { alone ->
      withExport(layered(source, source, 1f), "$transfer-edge-opaque") { opaque ->
        withExport(composition, "$transfer-edge") { read ->
          listOf(edge.slots.first.toInt() + edge.slots.count() / 4, edge.slots.first.toInt() + edge.slots.count() / 2)
            .forEach { slot ->
              val progress = transitionProgressAt(slot.toLong(), edge.slots, edge.easing)
              val weight = layerEdgeWeightOf(1.0, TransitionKind.Dissolve, LayerEdgeSense.In, progress)
              val inside = alone.patch(slot, INSIDE)
              val layer = opaque.patch(slot, INSIDE)

              assertApart(lightMix(inside, layer, weight, transfer), signalMix(inside, layer, weight), "slot $slot")
              assertNear(
                meanOf(read.patch(slot, INSIDE)),
                lightMix(inside, layer, weight, transfer),
                "$transfer edge dissolve at slot $slot weight $weight",
              )
            }
        }
      }
    }
  }

  private suspend fun assertEdgeWipes(transfer: HdrTransfer) {
    val source = MediaSource.ofPath(hdrFixture(transfer))
    val kind = TransitionKind.Wipe(TransitionEdge.Start)
    val composition = edged(source, kind)
    val resolved = resolvedOf(composition)
    val frame = resolved.output.size
    val pixels = pixelsOf(frame)
    val edge = edgeOf(composition)
    val slot = edge.slots.first.toInt() + edge.slots.count() / 2
    val progress = transitionProgressAt(slot.toLong(), edge.slots, edge.easing)
    val geometry = layerEdgeSpanOf(kind, TransitionEdge.Start, LayerEdgeSense.In, progress, pixels.width).length
    val shown = (pixels.left + geometry / 2).toFloat() / frame.width to INSIDE.second
    val hidden = (pixels.left + geometry + (pixels.width - geometry) / 2).toFloat() / frame.width to INSIDE.second

    geometry shouldBeGreaterThan WIPE_MARGIN
    (pixels.width - geometry) shouldBeGreaterThan WIPE_MARGIN
    withExport(compositionOf { clip(source) { trim(Duration.ZERO, 1.seconds) } }, "$transfer-wipe-alone") { alone ->
      withExport(layered(source, source, 1f), "$transfer-wipe-opaque") { opaque ->
        withExport(composition, "$transfer-wipe") { read ->
          assertApart(opaque.patch(slot, shown), alone.patch(slot, shown), "the layer against the primary on $transfer")
          assertNear(meanOf(read.patch(slot, shown)), meanOf(opaque.patch(slot, shown)), "$transfer wipe, shown side")
          assertNear(meanOf(read.patch(slot, hidden)), meanOf(alone.patch(slot, hidden)), "$transfer wipe, cut side")
        }
      }
    }
  }

  private suspend fun assertEdgeMoves(
    transfer: HdrTransfer,
    kind: TransitionKind,
  ) {
    val from =
      when (kind) {
        is TransitionKind.Slide -> kind.from
        is TransitionKind.Push -> kind.from
        else -> error("$kind does not move a layer")
      }
    val horizontal = from == TransitionEdge.Start || from == TransitionEdge.End
    val source = MediaSource.ofPath(hdrFixture(transfer))
    val solidCodes = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(SOLID)))
    val composition =
      compositionOf {
        clip(source) { trim(Duration.ZERO, 1.seconds) }
        track {
          placement(LayerPlacement(WIDE, HALF))
          solid(SOLID, 1.seconds) { transitionIn(kind, EDGE) }
        }
      }
    val frame = resolvedOf(composition).output.size
    val pixels = pixelsOf(frame)
    val edge = edgeOf(composition)
    val slot = edge.slots.first.toInt() + edge.slots.count() / 2
    val progress = transitionProgressAt(slot.toLong(), edge.slots, edge.easing)
    val extent = if (horizontal) pixels.width else pixels.height
    val span = layerEdgeSpanOf(kind, from, LayerEdgeSense.In, progress, extent)
    val offset = span.shift
    val start = span.start
    val length = span.length
    val spanStart = (if (horizontal) pixels.left else pixels.top) + start
    val shownAlong = spanStart + length / 2
    val hiddenAlong =
      if (offset < 0) {
        spanStart + length + abs(offset) / 2
      } else {
        (if (horizontal) pixels.left else pixels.top) + offset / 2
      }
    val centre = if (horizontal) INSIDE.second else INSIDE.first
    val shown = pointOf(shownAlong, centre, frame, horizontal)
    val hidden = pointOf(hiddenAlong, centre, frame, horizontal)

    abs(offset) shouldBeGreaterThan WIPE_MARGIN
    length shouldBeGreaterThan WIPE_MARGIN
    withExport(compositionOf { clip(source) { trim(Duration.ZERO, 1.seconds) } }, "$transfer-move-alone") { alone ->
      withExport(composition, "$transfer-move") { read ->
        val under = alone.patch(slot, shown)
        val expected = lightMix(under, under.map { solidCodes }, layerWeightOf(HALF), transfer)

        assertApart(expected, signalMix(under, under.map { solidCodes }, layerWeightOf(HALF)), "$kind on $transfer")
        assertNear(meanOf(read.patch(slot, shown)), expected, "$transfer $kind, shown side")
        assertNear(meanOf(read.patch(slot, hidden)), meanOf(alone.patch(slot, hidden)), "$transfer $kind, cut side")
      }
    }
  }

  private fun pointOf(
    along: Int,
    across: Float,
    frame: Size,
    horizontal: Boolean,
  ): Pair<Float, Float> =
    if (horizontal) {
      along.toFloat() / frame.width to across
    } else {
      across to
        along.toFloat() / frame.height
    }

  private fun layered(
    under: MediaSource,
    over: MediaSource,
    opacity: Float,
  ): Composition =
    compositionOf {
      clip(under) { trim(Duration.ZERO, 1.seconds) }
      track {
        placement(LayerPlacement(WIDE, opacity))
        clip(over) { trim(LAYER_FROM, LAYER_FROM + 1.seconds) }
      }
    }

  private fun edged(
    source: MediaSource,
    kind: TransitionKind,
  ): Composition =
    compositionOf {
      clip(source) { trim(Duration.ZERO, 1.seconds) }
      track {
        placement(LayerPlacement(WIDE))
        clip(source) {
          trim(LAYER_FROM, LAYER_FROM + 1.seconds)
          transitionIn(kind, EDGE)
        }
      }
    }

  private suspend fun edgeOf(composition: Composition): ResolvedTransition =
    checkNotNull(
      resolvedOf(composition)
        .tracks[1]
        .clips
        .first()
        .transitionIn,
    )

  private fun pixelsOf(frame: Size): PixelRect = layerRectOf(LayerPlacement(WIDE), frame).inWholePixelsOf(frame)

  private suspend fun resolvedOf(composition: Composition): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, SPEC)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun withExport(
    composition: Composition,
    name: String,
    body: suspend (Read) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-layer-hdr-$name.mp4"
    filmstrip.exportOrFail(composition, SPEC, path)
    try {
      body(Read(path, videoSamplesOf(path).map { it.at }))
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private class Read(
    private val path: String,
    private val times: List<Duration>,
  ) {
    fun patch(
      slot: Int,
      point: Pair<Float, Float>,
    ): List<IntArray> {
      val frame = hdrFrameOf(path, times[slot]) ?: error("could not decode slot $slot of $path")
      return frame.codesAround(point.first, point.second, PROBE_RADIUS).map { it.toIntArray() }
    }
  }

  private fun lightMix(
    from: List<IntArray>,
    to: List<IntArray>,
    weight: Double,
    transfer: HdrTransfer,
  ): List<IntArray> = from.zip(to) { earlier, later -> dissolvedHdrCodes(earlier, later, weight, transfer) }

  private fun signalMix(
    from: List<IntArray>,
    to: List<IntArray>,
    weight: Double,
  ): List<IntArray> = from.zip(to) { earlier, later -> IntArray(3) { dissolvedCode(earlier[it], later[it], weight) } }

  private fun meanOf(pixels: List<IntArray>): IntArray =
    IntArray(3) { channel -> ((pixels.sumOf { it[channel].toLong() } + pixels.size / 2) / pixels.size).toInt() }

  private fun assertApart(
    light: List<IntArray>,
    other: List<IntArray>,
    what: String,
  ) {
    val lit = meanOf(light)
    val flat = meanOf(other)
    withClue("$what lands on ${flat.toList()}, too near the light mix ${lit.toList()} to tell apart") {
      (lit.indices.maxOf { abs(lit[it] - flat[it]) } > 2 * HDR_CODE_TOLERANCE).shouldBeTrue()
    }
  }

  private fun assertNear(
    read: IntArray,
    expected: List<IntArray>,
    what: String,
  ) = assertNear(read, meanOf(expected), what)

  private fun assertNear(
    read: IntArray,
    expected: IntArray,
    what: String,
  ) {
    withClue("$what read ${read.toList()} against ${expected.toList()}") {
      read.indices.all { abs(read[it] - expected[it]) <= HDR_CODE_TOLERANCE }.shouldBeTrue()
    }
  }

  private companion object {
    const val RATE = 30
    const val SLOT = 15
    const val HALF = 0.5f
    const val THIRD = 1f / 3
    const val BYTE_MAX = 255.0
    const val HDR_CODE_TOLERANCE = 4
    const val PROBE_RADIUS = 2
    const val WIPE_MARGIN = 6
    const val KERNEL_LIMIT = "this device cannot compile a kernel"
    val INSIDE = 0.4f to 0.35f
    val OUTSIDE = 0.1f to 0.1f
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val TRANSLUCENT = ArgbColor(0x80FF2000L)
    val SOLID = ArgbColor(0xFFFF2000L)
    val LAYER_FROM = 1.seconds
    val EDGE = 400.milliseconds
    val TIMEOUT = 10.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        hdr = HdrMode.KeepHdr,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(FrameRate.of(RATE))
  }
}
