package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.encodesHdr
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.webcodecs.BrowserHdrMediaTest.Companion.CHROMA_TOLERANCE
import dev.jordond.filmstrip.webcodecs.BrowserHdrMediaTest.Companion.LUMA_TOLERANCE
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalFilmstripApi::class)
class BrowserHdrLayerMediaTest {
  @Test
  fun aPqLayerAtAHalfMixesInDisplayLight() = runTest { assertLayerMixes(HdrTransfer.Pq, Layer.Half) }

  @Test
  fun anHlgLayerAtAHalfMixesInDisplayLight() = runTest { assertLayerMixes(HdrTransfer.Hlg, Layer.Half) }

  @Test
  fun aDissolveAtAPqLayersEdgeScalesTheWeightInLight() = runTest { assertLayerMixes(HdrTransfer.Pq, Layer.Edge) }

  @Test
  fun aDissolveAtAnHlgLayersEdgeScalesTheWeightInLight() = runTest { assertLayerMixes(HdrTransfer.Hlg, Layer.Edge) }

  @Test
  fun aTranslucentPqSolidLayerMixesAtItsAlphaTimesTheWeightInLight() = runTest { assertSolidAlphaMixes(HdrTransfer.Pq) }

  @Test
  fun aTranslucentHlgSolidLayerMixesAtItsAlphaTimesTheWeightInLight() =
    runTest { assertSolidAlphaMixes(HdrTransfer.Hlg) }

  private suspend fun assertSolidAlphaMixes(transfer: HdrTransfer) {
    if (!webCodecsFilmstrip().encodesHdr()) return
    val under = MediaSource.ofBytes(makeHdrClip(transfer, SIDE, SIDE, FRAMES, RATE) { CLIP_A })
    val underCodes = codesOf(under, transfer)

    suspend fun centreOf(argb: Int): IntArray {
      val solidLayer = MediaSource.Solid(ArgbColor(argb), SOLID_HOLD)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(under))),
              Track(listOf(Clip(solidLayer)), placement = LayerPlacement(WIDE)),
            ),
          audio = AudioSpec.Remove,
        )
      return decodeTenBitFrames(outputOf(exportOf(composition, MediaSink.Uri(""), SPEC)), transfer)[MIDDLE_SLOT]
        .codesAt(MIDDLE, MIDDLE)
    }

    val solid = centreOf(SOLID_ARGB)
    val translucent = centreOf(HALF_SOLID_ARGB)
    val expected = dissolvedHdrCodes(underCodes, solid, layerWeightOf(1f, SOLID_ALPHA), transfer)
    val flat = IntArray(3) { dissolvedCode(underCodes[it], solid[it], layerWeightOf(1f, SOLID_ALPHA)) }
    withClue("$transfer translucent solid: the fixture cannot tell a signal mix from light") {
      separated(flat, expected) shouldBe true
    }
    assertNear(translucent, expected, "$transfer translucent solid at its alpha")
  }

  @Test
  fun aPqWipeSlideAndPushAtALayersEdgeCutTheLightMixOnTheSharedGeometry() =
    runTest(timeout = CUTS_TIMEOUT) { assertCuts(HdrTransfer.Pq) }

  @Test
  fun anHlgWipeSlideAndPushAtALayersEdgeCutTheLightMixOnTheSharedGeometry() =
    runTest(timeout = CUTS_TIMEOUT) { assertCuts(HdrTransfer.Hlg) }

  private suspend fun assertCuts(transfer: HdrTransfer) {
    if (!webCodecsFilmstrip().encodesHdr()) return
    val under = MediaSource.ofBytes(makeHdrClip(transfer, SIDE, SIDE, FRAMES, RATE) { CLIP_A })
    val over = MediaSource.ofBytes(makeHdrClip(transfer, SIDE, SIDE, FRAMES, RATE) { CLIP_B })
    val underCodes = codesOf(under, transfer)
    val shown = dissolvedHdrCodes(underCodes, codesOf(over, transfer), layerWeightOf(HALF), transfer)
    for (from in listOf(TransitionEdge.Start, TransitionEdge.Bottom)) {
      for (build in CUTS) {
        for (sense in LayerEdgeSense.entries) {
          assertCut(transfer, under, over, build(from), from, sense, underCodes, shown)
        }
      }
    }
  }

  private suspend fun assertCut(
    transfer: HdrTransfer,
    under: MediaSource,
    over: MediaSource,
    kind: TransitionKind,
    from: TransitionEdge,
    sense: LayerEdgeSense,
    underCodes: IntArray,
    shown: IntArray,
  ) {
    val transition = Transition(kind, WINDOW)
    val clip =
      if (sense ==
        LayerEdgeSense.In
      ) {
        Clip(over).withTransitionIn(transition)
      } else {
        Clip(over).withTransitionOut(transition)
      }
    val composition =
      Composition(
        tracks =
          listOf(Track(listOf(Clip(under))), Track(listOf(clip), placement = LayerPlacement(WIDE, HALF))),
        audio = AudioSpec.Remove,
      )
    val render = renderOf(composition, SPEC)
    val layerClip =
      render.layers
        .first()
        .clips
        .first()
    val edge = checkNotNull(if (sense == LayerEdgeSense.In) layerClip.transitionIn else layerClip.transitionOut)
    val slot = edge.slots.first + (edge.slots.last - edge.slots.first) * 3 / 8
    val pixels = render.layers.first().scissor
    val across = from == TransitionEdge.Start || from == TransitionEdge.End
    val extent = if (across) pixels.width else pixels.height
    val span = layerEdgeSpanOf(kind, from, sense, transitionProgressAt(slot, edge.slots, edge.easing), extent)
    val length = span.length
    val start = span.start
    val label = "$transfer $kind from $from $sense at slot $slot"
    (length > 2 * MARGIN && extent - length > 2 * MARGIN) shouldBe true

    val frame =
      decodeTenBitFrames(outputOf(exportOf(composition, MediaSink.Uri(""), SPEC)), transfer)[slot.toInt()]
    val origin = if (across) pixels.left else pixels.top
    val middle = if (across) (pixels.top + pixels.bottom) / 2 else (pixels.left + pixels.right) / 2
    val read = { along: Int ->
      val x = if (across) origin + along else middle
      val y = if (across) middle else origin + along
      frame.codesAt((x + HALF_PIXEL) / SIDE, (y + HALF_PIXEL) / SIDE)
    }
    listOf(start + MARGIN, start + length - 1 - MARGIN).forEach { along ->
      assertNear(read(along), shown, "$label, shown at $along", CUT_SLACK)
    }
    (0 until extent)
      .filter { it < start - MARGIN || it >= start + length + MARGIN }
      .forEach { along -> assertNear(read(along), underCodes, "$label, cut at $along", CUT_SLACK) }
  }

  private enum class Layer { Half, Edge }

  private suspend fun assertLayerMixes(
    transfer: HdrTransfer,
    layer: Layer,
  ) {
    if (!webCodecsFilmstrip().encodesHdr()) return
    val under = MediaSource.ofBytes(makeHdrClip(transfer, SIDE, SIDE, FRAMES, RATE) { CLIP_A })
    val over = MediaSource.ofBytes(makeHdrClip(transfer, SIDE, SIDE, FRAMES, RATE) { CLIP_B })
    val underCodes = codesOf(under, transfer)
    val overCodes = codesOf(over, transfer)
    val opacity = if (layer == Layer.Edge) 1f else HALF
    val clip =
      when (layer) {
        Layer.Edge -> Clip(over).withTransitionIn(Transition(TransitionKind.Dissolve, WINDOW))
        Layer.Half -> Clip(over)
      }
    val composition =
      Composition(
        tracks =
          listOf(
            Track(listOf(Clip(under))),
            Track(listOf(clip), placement = LayerPlacement(WIDE, opacity)),
          ),
        audio = AudioSpec.Remove,
      )
    val edge =
      renderOf(composition, SPEC)
        .layers
        .first()
        .clips
        .first()
        .transitionIn
    val slot = if (edge == null) MIDDLE_SLOT.toLong() else edge.slots.first + (edge.slots.last - edge.slots.first) / 4
    val weight =
      when {
        layer == Layer.Half -> {
          layerWeightOf(opacity)
        }
        else -> {
          layerEdgeWeightOf(
            1.0,
            TransitionKind.Dissolve,
            LayerEdgeSense.In,
            transitionProgressAt(slot, checkNotNull(edge).slots, edge.easing),
          )
        }
      }
    val frames = decodeTenBitFrames(outputOf(exportOf(composition, MediaSink.Uri(""), SPEC)), transfer)
    val expected = dissolvedHdrCodes(underCodes, overCodes, weight, transfer)
    val flat = IntArray(3) { dissolvedCode(underCodes[it], overCodes[it], weight) }

    withClue("$transfer $layer at slot $slot weight $weight: the fixture cannot tell a signal mix from light") {
      separated(flat, expected) shouldBe true
    }
    assertNear(frames[slot.toInt()].codesAt(MIDDLE, MIDDLE), expected, "$transfer $layer inside the rect")
    assertNear(frames[slot.toInt()].codesAt(OUTSIDE, OUTSIDE), underCodes, "$transfer $layer outside the rect")
  }

  private suspend fun codesOf(
    source: MediaSource,
    transfer: HdrTransfer,
  ): IntArray = decodeTenBitFrames(source, transfer).first().codesAt(MIDDLE, MIDDLE)

  private fun assertNear(
    read: IntArray,
    expected: IntArray,
    where: String,
    slack: Int = 1,
  ) {
    withClue(where + " read " + read.toList() + " where the shared light mix is " + expected.toList()) {
      (abs(read[0] - expected[0]) <= slack * LUMA_TOLERANCE) shouldBe true
      (abs(read[1] - expected[1]) <= slack * CHROMA_TOLERANCE) shouldBe true
      (abs(read[2] - expected[2]) <= slack * CHROMA_TOLERANCE) shouldBe true
    }
  }

  private fun separated(
    rival: IntArray,
    expected: IntArray,
  ): Boolean =
    abs(rival[0] - expected[0]) > 2 * LUMA_TOLERANCE ||
      abs(rival[1] - expected[1]) > 2 * CHROMA_TOLERANCE ||
      abs(rival[2] - expected[2]) > 2 * CHROMA_TOLERANCE

  private companion object {
    val RATE = FrameRate.of(25)
    val SPEC =
      ExportSpec(
        videoRate = VideoRate.Fixed(MEASURING_BITRATE),
        audioCodec = AudioCodec.None,
        frameRate = RATE,
        hdr = HdrMode.KeepHdr,
      )
    val WINDOW = 400.milliseconds
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val CLIP_A = floatArrayOf(900f, 120f, 40f)
    val CLIP_B = floatArrayOf(40f, 300f, 800f)
    const val SIDE = 64
    const val FRAMES = 20
    const val MIDDLE_SLOT = 10
    const val MARGIN = 5
    const val CUT_SLACK = 4
    const val HALF_PIXEL = 0.5
    val CUTS_TIMEOUT = 5.minutes
    val CUTS =
      listOf<(TransitionEdge) -> TransitionKind>(
        { TransitionKind.Wipe(it) },
        { TransitionKind.Slide(it) },
        { TransitionKind.Push(it) },
      )
    const val HALF = 0.5f
    const val SOLID_ARGB = 0xFFC8A03C.toInt()
    const val SOLID_ALPHA = 128 / 255.0
    const val HALF_SOLID_ARGB = 0x80C8A03C.toInt()
    val SOLID_HOLD = 800.milliseconds
    const val MIDDLE = 0.5
    const val OUTSIDE = 0.1
  }
}
