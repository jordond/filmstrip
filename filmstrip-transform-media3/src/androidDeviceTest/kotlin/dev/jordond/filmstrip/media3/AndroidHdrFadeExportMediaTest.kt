package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.CompositionBuilder
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HLG_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_PQ_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.test.tenBitFrameCodesAt
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidHdrFadeExportMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aFirstClipFadesInFromAColourOnKeptPqInDisplayLight() =
    runTest(timeout = TIMEOUT) { assertFades(HDR_CLIP, HdrTransfer.Pq, FADE_IN) }

  @Test
  fun aFirstClipFadesInFromAColourOnKeptHlgInDisplayLight() =
    runTest(timeout = TIMEOUT) { assertFades(HLG_CLIP, HdrTransfer.Hlg, FADE_IN) }

  @Test
  fun aLastClipFadesOutToAColourOnKeptPqInDisplayLight() =
    runTest(timeout = TIMEOUT) { assertFades(HDR_CLIP, HdrTransfer.Pq, FADE_OUT) }

  @Test
  fun aLastClipFadesOutToAColourOnKeptHlgInDisplayLight() =
    runTest(timeout = TIMEOUT) { assertFades(HLG_CLIP, HdrTransfer.Hlg, FADE_OUT) }

  @Test
  fun aFadeThroughBetweenTwoKeptPqClipsMixesBothSidesInDisplayLight() =
    runTest(timeout = TIMEOUT) { assertFades(HDR_CLIP, HdrTransfer.Pq, FADE_THROUGH) }

  @Test
  fun aFadeThroughBetweenTwoKeptHlgClipsMixesBothSidesInDisplayLight() =
    runTest(timeout = TIMEOUT) { assertFades(HLG_CLIP, HdrTransfer.Hlg, FADE_THROUGH) }

  @Test
  fun aDissolveBetweenTwoKeptPqClipsIsRefusedForTheFrameProcessorsGrade() =
    runTest(timeout = TIMEOUT) {
      probe.filmstrip.assumeEncodesHdr()
      val source = probe.fixture(HDR_CLIP)
      val edit =
        compositionOf {
          clip(source)
          clip(source) { transitionIn(TransitionKind.Dissolve, EDGE) }
        }

      val verdict = probe.filmstrip.plan(edit, SPEC).shouldBeInstanceOf<Verdict.Incapable>()

      val refusal = verdict.reasons.single().shouldBeInstanceOf<FilmstripError.InvalidComposition>()
      refusal.problem shouldBe CompositionProblem.TransitionUnsupported
      refusal.message shouldBe MEDIA3_PQ_ONE_VIDEO_INPUT
    }

  private suspend fun assertFades(
    clip: String,
    transfer: HdrTransfer,
    shape: Shape,
  ) {
    probe.filmstrip.assumeEncodesHdr()
    val source = probe.fixture(clip)
    val faded = probe.export(compositionOf { shape.faded(this, source) }, SPEC)
    val plain = probe.export(compositionOf { shape.plain(this, source) }, SPEC)
    val colour = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(COLOUR)))

    shape.edges.forEach { edge ->
      val count = edge.window.count()
      listOf(edge.window.first + count / 2 - 1, edge.window.first + count / 5).forEach { slot ->
        val picture = codesAt(plain, slot)
        val from = if (edge.colourIsLater) picture else colour
        val to = if (edge.colourIsLater) colour else picture
        val progress = transitionProgressAt(slot, edge.window, Easing.Linear)
        val light = dissolvedHdrCodes(from, to, progress, transfer)
        val signal = IntArray(CHANNELS) { dissolvedCode(from[it], to[it], progress) }
        withClue(
          "$transfer slot $slot at $progress: the light mix ${light.toList()} and the code mix ${signal.toList()}",
        ) {
          distance(light, signal) shouldBeGreaterThan 2 * PATCH_NOISE
        }
        val read = codesAt(faded, slot)
        withClue("$transfer slot $slot at $progress read ${read.toList()} against the light mix ${light.toList()}") {
          distance(read, light) shouldBeLessThanOrEqual PATCH_NOISE
        }
      }
    }

    val pure = codesAt(faded, PURE_SLOT)
    val expected = codesAt(plain, PURE_SLOT)
    withClue("$transfer slot $PURE_SLOT outside the window read ${pure.toList()} against ${expected.toList()}") {
      distance(pure, expected) shouldBeLessThanOrEqual PATCH_NOISE
    }
  }

  private fun codesAt(
    file: File,
    slot: Long,
  ): IntArray = tenBitFrameCodesAt(file, outputSlotTime(slot, RATE)).codesAt(0.5f, 0.5f)

  private fun distance(
    read: IntArray,
    expected: IntArray,
  ): Int = read.indices.maxOf { abs(read[it] - expected[it]) }

  private class Edge(
    val window: LongRange,
    val colourIsLater: Boolean,
  )

  private class Shape(
    val faded: CompositionBuilder.(MediaSource) -> Unit,
    val plain: CompositionBuilder.(MediaSource) -> Unit,
    val edges: List<Edge>,
  )

  private companion object {
    val RATE = FrameRate.of(30)
    val SPEC =
      ExportSpec(heightPx = 360, videoRate = VideoRate.Fixed(Bitrate.mbps(DETAIL_MBPS)), hdr = HdrMode.KeepHdr)
        .withFrameRate(RATE)
    const val DETAIL_MBPS = 20
    val EDGE = 400.milliseconds
    val COLOUR = ArgbColor(0xFF2060C0.toInt())
    const val CHANNELS = 3
    const val PURE_SLOT = 30L

    val FADE_IN =
      Shape(
        faded = { source ->
          clip(source) { transitionIn(TransitionKind.Dissolve, EDGE) }
          fill(Fill.Solid(COLOUR))
        },
        plain = { source ->
          clip(source)
          fill(Fill.Solid(COLOUR))
        },
        edges = listOf(Edge(0L..11L, colourIsLater = false)),
      )

    val FADE_OUT =
      Shape(
        faded = { source -> clip(source) { transitionOut(TransitionKind.FadeThrough(COLOUR), EDGE * 2) } },
        plain = { source -> clip(source) },
        edges = listOf(Edge(48L..59L, colourIsLater = true)),
      )

    val FADE_THROUGH =
      Shape(
        faded = { source ->
          clip(source)
          clip(source) { transitionIn(TransitionKind.FadeThrough(COLOUR), EDGE * 2) }
        },
        plain = { source ->
          clip(source)
          clip(source)
        },
        edges = listOf(Edge(48L..59L, colourIsLater = true), Edge(60L..71L, colourIsLater = false)),
      )
  }
}
