package dev.jordond.filmstrip.ffmpeg.hdr

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.lowering.hdrPaintCodes
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.CODE_TOLERANCE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.pointIn
import dev.jordond.filmstrip.ffmpeg.support.tenBitCodesAt
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class FfmpegLayerHdrMediaTest {
  private val fixture = FfmpegExportFixture()
  private val spec: ExportSpec = COLOR_READ_HDR_SPEC.withFrameRate(FrameRate.of(RATE))

  private class Layer(
    val colour: ArgbColor,
    val rect: NormalizedRect,
    val opacity: Float,
    val start: Duration,
    val length: Duration,
    val dissolveIn: Duration? = null,
    val source: MediaSource = MediaSource.Solid(colour, length),
  ) {
    val alpha: Double get() = colour.alpha / OPAQUE
  }

  private fun composition(
    transfer: HdrTransfer,
    layers: List<Layer>,
  ): Composition {
    val hdr = MediaSource.ofPath((if (transfer == HdrTransfer.Pq) fixture.hdr else fixture.hdrHlg).absolutePath)
    return compositionOf {
      solid(PRIMARY, PRIMARY_LENGTH)
      clip(hdr) { trim(Duration.ZERO, TAIL) }
      frame(OutputFrame.Fixed(FRAME))
      layers.forEach { layer ->
        track {
          start(layer.start)
          placement(layer.rect, layer.opacity)
          clip(layer.source) { layer.dissolveIn?.let { transitionIn(TransitionKind.Dissolve, it) } }
        }
      }
    }
  }

  private suspend fun exported(composition: Composition): File {
    val output = File.createTempFile("filmstrip-hdr-layer", ".mp4").also { it.delete() }
    val plan =
      when (val verdict = fixture.filmstrip.plan(composition, spec)) {
        is Verdict.Capable -> verdict.plan
        is Verdict.Degraded -> verdict.plan
        is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
      }
    val finished =
      fixture.filmstrip
        .export(plan, MediaSink.ofPath(output.absolutePath))
        .toList()
        .last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()
    return output
  }

  private fun File.codesAt(
    slot: Int,
    x: Float,
  ): IntArray =
    tenBitCodesAt(
      this,
      pointIn(x, Y, FRAME),
      (outputSlotTime(slot.toLong(), FrameRate.of(RATE)) - 1.milliseconds).coerceAtLeast(Duration.ZERO),
    )

  private fun assertCodes(
    clue: String,
    read: IntArray,
    expected: IntArray,
  ) {
    val distance = read.indices.maxOf { abs(read[it] - expected[it]) }
    withClue(
      "$clue read ${read.toList()}, expected ${expected.toList()}",
    ) { (distance <= CODE_TOLERANCE) shouldBe true }
  }

  private fun lit(
    transfer: HdrTransfer,
    under: IntArray,
    colour: ArgbColor,
    weight: Double,
  ): IntArray = dissolvedHdrCodes(under, hdrPaintCodes(colour, transfer), weight, transfer)

  private suspend fun assertMiddle(transfer: HdrTransfer) {
    val under = hdrPaintCodes(PRIMARY, transfer)
    val opaque = Layer(GREEN, WIDE, HALF, LAYER_START, LAYER_LENGTH)
    val translucent =
      Layer(
        ArgbColor((TRANSLUCENT_ALPHA shl ALPHA_SHIFT) or (GREEN.argb and RGB)),
        WIDE,
        HALF,
        LAYER_START,
        LAYER_LENGTH,
      )
    val alone = exported(composition(transfer, emptyList()))
    listOf(opaque, translucent).forEach { layer ->
      val file = exported(composition(transfer, listOf(layer)))
      val weight = layerWeightOf(layer.opacity, layer.alpha)
      assertCodes(
        "$transfer weight $weight in the layer",
        file.codesAt(MIDDLE, CENTRE),
        lit(transfer, under, GREEN, weight),
      )
      assertCodes("$transfer beside the layer", file.codesAt(MIDDLE, BESIDE), under)
      assertCodes(
        "$transfer before the layer",
        file.codesAt(BEFORE, CENTRE),
        alone.codesAt(BEFORE, CENTRE).also {
          assertCodes("alone", it, under)
        },
      )
      assertCodes("$transfer after the layer", file.codesAt(AFTER, CENTRE), under)
      file.delete()
    }
    alone.delete()
  }

  @Test
  fun `a PQ layer mixes in light at a half and over a translucent pixel`() =
    runTest(timeout = TIMEOUT) {
      assertMiddle(HdrTransfer.Pq)
    }

  @Test
  fun `an HLG layer mixes in light at a half and over a translucent pixel`() =
    runTest(timeout = TIMEOUT) {
      assertMiddle(HdrTransfer.Hlg)
    }

  private suspend fun assertEdge(transfer: HdrTransfer) {
    val under = hdrPaintCodes(PRIMARY, transfer)
    val hdr = MediaSource.ofPath((if (transfer == HdrTransfer.Pq) fixture.hdr else fixture.hdrHlg).absolutePath)
    val layer = Layer(GREEN, WIDE, 1f, LAYER_START, LAYER_LENGTH, dissolveIn = EDGE, source = hdr)
    val opaque = Layer(GREEN, WIDE, 1f, LAYER_START, LAYER_LENGTH, source = hdr)
    val composition = composition(transfer, listOf(layer))
    val lowered = fixture.plannedLowering(composition, spec, listOf(hdr, MediaSource.Solid(PRIMARY, PRIMARY_LENGTH)))
    val transition =
      lowered.export.composition
        .shouldNotBeNull()
        .tracks[1]
        .clips
        .first()
        .transitionIn
        .shouldNotBeNull()
    val slot = (transition.slots.first + (transition.slots.last - transition.slots.first) / 3).toInt()
    val progress = transitionProgressAt(slot.toLong(), transition.slots, transition.easing)
    val weight = layerEdgeWeightOf(layer.opacity.toDouble(), TransitionKind.Dissolve, LayerEdgeSense.In, progress)
    val file = exported(composition)
    val whole = exported(composition(transfer, listOf(opaque)))
    val over = whole.codesAt(slot, CENTRE)
    assertCodes(
      "$transfer edge slot $slot weight $weight",
      file.codesAt(slot, CENTRE),
      dissolvedHdrCodes(under, over, weight, transfer),
    )
    file.delete()
    whole.delete()
  }

  @Test
  fun `a PQ dissolve at a layer's edge mixes the scaled weight in light`() =
    runTest(timeout = TIMEOUT) {
      assertEdge(HdrTransfer.Pq)
    }

  @Test
  fun `an HLG dissolve at a layer's edge mixes the scaled weight in light`() =
    runTest(timeout = TIMEOUT) {
      assertEdge(HdrTransfer.Hlg)
    }

  private suspend fun assertTwo(
    transfer: HdrTransfer,
    second: Layer,
    first: Layer,
    reads: List<Triple<Int, Float, List<Layer>>>,
  ) {
    val under = hdrPaintCodes(PRIMARY, transfer)
    val file = exported(composition(transfer, listOf(first, second)))
    reads.forEach { (slot, x, active) ->
      val expected =
        active.fold(
          under,
        ) { codes, layer -> lit(transfer, codes, layer.colour, layerWeightOf(layer.opacity, layer.alpha)) }
      assertCodes("$transfer slot $slot at $x", file.codesAt(slot, x), expected)
    }
    file.delete()
  }

  private fun disjoint(): Pair<Layer, Layer> =
    Layer(GREEN, WIDE, HALF, 300.milliseconds, 300.milliseconds) to
      Layer(WHITE, WIDE, HALF, 900.milliseconds, 300.milliseconds)

  private fun overlapping(): Pair<Layer, Layer> =
    Layer(GREEN, WIDE, HALF, 300.milliseconds, 900.milliseconds) to
      Layer(WHITE, LATE, HALF, 600.milliseconds, 900.milliseconds)

  @Test
  fun `two disjoint layers each mix in light over their own run`() =
    runTest(timeout = TIMEOUT) {
      val (a, b) = disjoint()
      listOf(HdrTransfer.Pq, HdrTransfer.Hlg).forEach { transfer ->
        assertTwo(
          transfer,
          b,
          a,
          listOf(Triple(14, CENTRE, listOf(a)), Triple(24, CENTRE, emptyList()), Triple(31, CENTRE, listOf(b))),
        )
      }
    }

  @Test
  fun `two overlapping layers mix in light in list order`() =
    runTest(timeout = TIMEOUT) {
      val (a, b) = overlapping()
      listOf(HdrTransfer.Pq, HdrTransfer.Hlg).forEach { transfer ->
        assertTwo(
          transfer,
          b,
          a,
          listOf(
            Triple(14, CENTRE, listOf(a)),
            Triple(30, CENTRE, listOf(a, b)),
            Triple(30, BESIDE_LATE, listOf(a)),
            Triple(42, CENTRE, listOf(b)),
          ),
        )
      }
    }

  @Test
  fun `a layer that runs to the end of the composition mixes through its last slot`() =
    runTest(timeout = TIMEOUT) {
      val last = Layer(GREEN, WIDE, HALF, 1500.milliseconds, 500.milliseconds)
      listOf(HdrTransfer.Pq, HdrTransfer.Hlg).forEach { transfer ->
        val file = exported(composition(transfer, listOf(last)))
        assertCodes("$transfer before", file.codesAt(40, CENTRE), hdrPaintCodes(PRIMARY, transfer))
        assertCodes(
          "$transfer inside",
          file.codesAt(48, CENTRE),
          lit(transfer, hdrPaintCodes(PRIMARY, transfer), GREEN, 0.5),
        )
        file.delete()
      }
    }

  private companion object {
    const val RATE = 30
    const val OPAQUE = 255.0
    const val ALPHA_SHIFT = 24
    const val RGB = 0xFFFFFF
    const val TRANSLUCENT_ALPHA = 0x80
    const val HALF = 0.5f
    const val Y = 0.5f
    const val CENTRE = 0.5f
    const val BESIDE = 0.1f
    const val BESIDE_LATE = 0.3f
    const val MIDDLE = 15
    const val BEFORE = 4
    const val AFTER = 40
    val FRAME = Size(320, 180)
    val PRIMARY = AuthoredColors.MID_GREY
    val GREEN = AuthoredColors.MID_GREEN
    val WHITE = ArgbColor.White
    val PRIMARY_LENGTH = 1800.milliseconds
    val TAIL = 200.milliseconds
    val LAYER_START = 300.milliseconds
    val LAYER_LENGTH = 400.milliseconds
    val EDGE = 300.milliseconds
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val LATE = NormalizedRect(0.4f, 0.25f, 0.9f, 0.75f)
  }
}
