package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.color.HDR_REFERENCE_WHITE_NITS
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.srgbToLinear
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import dev.jordond.filmstrip.effects.overlay.OverlayOffset
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.effects.overlay.slideIn
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.CODE_TOLERANCE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.ExportedOverlay
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.CAPABILITIES
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.FIXTURE_SIZE
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.attributes
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.FULL_SCALE
import dev.jordond.filmstrip.ffmpeg.support.centreOf
import dev.jordond.filmstrip.ffmpeg.support.channelsOf
import dev.jordond.filmstrip.ffmpeg.support.containedRect
import dev.jordond.filmstrip.ffmpeg.support.drawnProbe
import dev.jordond.filmstrip.ffmpeg.support.drawnRect
import dev.jordond.filmstrip.ffmpeg.support.frameTime
import dev.jordond.filmstrip.ffmpeg.support.opensOn
import dev.jordond.filmstrip.ffmpeg.support.pointIn
import dev.jordond.filmstrip.ffmpeg.support.tenBitCodesAt
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREEN
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREY
import dev.jordond.filmstrip.test.HdrOverlayCells
import dev.jordond.filmstrip.test.HdrOverlayCells.BLACK
import dev.jordond.filmstrip.test.HdrOverlayCells.WHITE
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/**
 * Image overlays on a kept HDR grade, read back as ten-bit codes against where the shared HDR light puts each color.
 *
 * A composition overlay is drawn over the top letterbox bar of the HDR fixture contained in a portrait frame, so the
 * background is a flat fill, or an opaque overlay drawn first, rather than a picture. Every expected code is
 * [HdrOverlayCells.Cell.codes] of the cell drawn. A blend that misses is reported next to where the cell's signal blend
 * and sRGB blend land, so the failure says which wrong blend ran.
 */
class FfmpegOverlayHdrMediaTest : FfmpegOverlayHdrCase() {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `an opaque overlay on a kept PQ grade lands where the shared light puts its color`() =
    runTest(timeout = TIMEOUT) { assertOpaqueLandings(HdrTransfer.Pq) }

  @Test
  fun `an opaque overlay on a kept HLG grade lands where the shared light puts its color`() =
    runTest(timeout = TIMEOUT) { assertOpaqueLandings(HdrTransfer.Hlg) }

  @Test
  fun `partial alpha on a kept PQ grade blends in linear light`() =
    runTest(timeout = TIMEOUT) { assertLinearBlends(HdrTransfer.Pq) }

  @Test
  fun `partial alpha on a kept HLG grade blends in linear light`() =
    runTest(timeout = TIMEOUT) { assertLinearBlends(HdrTransfer.Hlg) }

  @Test
  fun `the blend bound is inside the widest one a blend cell still catches a wrong blend at`() {
    withClue("a blend bound of $CODE_TOLERANCE passes one") {
      (CODE_TOLERANCE <= HdrOverlayCells.MAX_BLEND_TOLERANCE).shouldBeTrue()
    }
  }

  // An overlay drawn from its raw sRGB codes, or without the turn from BT.709 to BT.2020 primaries, is the nearest
  // wrong answer for an opaque cell. On a colored cell both land far enough off that the fill's bound tells them
  // apart.
  @Test
  fun `a wrong opaque overlay lands outside twice the fill's bound on a colored cell`() {
    val colored = HdrOverlayCells.CELLS.filter { it.opacity == 1f && it.isColored() }
    withClue("the grid has no colored opaque cell") { colored.isNotEmpty().shouldBeTrue() }
    for (transfer in HdrTransfer.entries) {
      for (cell in colored) {
        val rule = cell.codes(transfer)
        val (red, green, blue) = channelsOf(cell.overlay).toList().map { it / FULL_SCALE }
        val raw = tenBitCodesFromSignal(floatArrayOf(red, green, blue))
        val unrotated = floatArrayOf(red, green, blue).map { srgbToLinear(it) * HDR_REFERENCE_WHITE_NITS }
        val wrongs =
          mapOf(
            "its raw sRGB codes" to raw,
            "BT.709 primaries" to tenBitCodesFromSignal(transfer.signalFromNits(unrotated.toFloatArray())),
          )
        wrongs.forEach { (name, wrong) ->
          val miss = rule.indices.maxOf { abs(wrong[it] - rule[it]) }
          withClue(
            "$transfer ${hex(cell.overlay)} drawn from $name lands $miss codes from ${rule.toList()}, " +
              "too close for a bound of $CODE_TOLERANCE to tell apart",
          ) { (2 * CODE_TOLERANCE < miss).shouldBeTrue() }
        }
      }
    }
  }

  @Test
  fun `a fading overlay on a kept PQ grade lands where the rule puts each frame's opacity`() =
    runTest(timeout = TIMEOUT) { assertFadeLandings(HdrTransfer.Pq) }

  @Test
  fun `a fading overlay on a kept HLG grade lands where the rule puts each frame's opacity`() =
    runTest(timeout = TIMEOUT) { assertFadeLandings(HdrTransfer.Hlg) }

  // The slide moves the overlay along the bar, and the branch it moves is the one carried onto the grade's signal, so
  // the expressions have to move the picture after the pre-map. MID_GREEN is read so a matrix left at BT.601 on the
  // way into the grade's YUV shows up in the chroma.
  @Test
  fun `an animated overlay on a kept grade is drawn where the sampler puts it`() =
    runTest(timeout = TIMEOUT) {
      val transfer = HdrTransfer.Pq
      val sliding = overlay(MID_GREEN, animation = slideIn(OverlayOffset(SLIDE_FRACTION, 0f), RAMP))
      val exported = exportedOverFill(transfer, MID_GREY, sliding)
      val size = exported.plan.output.size
      val span = TimeRange.of(Duration.ZERO, exported.plan.duration)
      val quarter = RAMP / 4
      val threeQuarters = RAMP * 3 / 4
      val early = drawnProbe(sliding, size, span, quarter)
      val late = drawnProbe(sliding, size, span, threeQuarters)
      val drawn = HdrOverlayCells.Cell(MID_GREEN, MID_GREY, 1f).codes(transfer)
      val fill = HdrOverlayCells.Cell(MID_GREY, MID_GREY, 1f).codes(transfer)
      withClue(
        "the slide's ${drawn.toList()} sits too close to the bar's ${fill.toList()} to tell one from the other",
      ) {
        drawn.indices.any { abs(drawn[it] - fill[it]) > 2 * CODE_TOLERANCE }.shouldBeTrue()
      }

      assertCodes(tenBitCodesAt(exported.file, early, quarter), drawn, "the slide at $quarter")
      assertCodes(
        tenBitCodesAt(exported.file, late, threeQuarters),
        drawn,
        "the slide at $threeQuarters",
      )
      assertCodes(tenBitCodesAt(exported.file, late, quarter), fill, "the bar at $late before the slide reaches it")

      exported.file.delete()
    }

  // The size moves on the branch carried onto the grade's signal, so no converter may sit after its scale. Read on the
  // frame in the middle of the ramp, at the centre of the drawn rectangle and in the band the picture only reaches by
  // growing, both inside the bar.
  @Test
  fun `a growing overlay on a kept PQ grade is drawn at the size the sampler answers`() =
    runTest(timeout = TIMEOUT) {
      val transfer = HdrTransfer.Pq
      val growing = overlay(MID_GREEN, animation = GROW)
      val exported = exportedOverFill(transfer, MID_GREY, growing)
      val size = exported.plan.output.size
      val span = TimeRange.of(Duration.ZERO, exported.plan.duration)
      val rate = exported.plan.output.frameRate
      val index = (RAMP.toDouble(DurationUnit.SECONDS) * rate.toDouble()).toInt() / 2
      val middle = frameTime(index, rate)
      val opened = drawnRect(growing, size, span, Duration.ZERO)
      val grown = drawnRect(growing, size, span, middle)
      val content = containedRect(FIXTURE_SIZE, size)
      withClue("the grown overlay at $grown is not inside the bar above $content") {
        (grown.bottom < content.top).shouldBeTrue()
      }
      val drawn = HdrOverlayCells.Cell(MID_GREEN, MID_GREY, 1f).codes(transfer)
      val probes =
        mapOf(
          "the centre" to centreOf(grown, size),
          "the grown band" to pointIn((opened.right + grown.right) / 2, (opened.bottom + grown.bottom) / 2, size),
        )

      probes.forEach { (where, probe) ->
        assertCodes(tenBitCodesAt(exported.file, probe, opensOn(index, exported.plan)), drawn, "$where on frame $index")
      }

      exported.file.delete()
    }

  @Test
  fun `a text overlay is blended in linear light on a kept grade`() {
    val withText =
      RenderCapabilities(
        api = CAPABILITIES.api,
        supportsFragmentShader = false,
        supportsComputeShader = false,
        supportsHdr = true,
        colorSpaces = CAPABILITIES.colorSpaces,
        maxTextureSize = CAPABILITIES.maxTextureSize,
        features = setOf(RenderFeature.TextRendering),
      )
    val resolution =
      BuiltInEffectResolver().resolve(TextOverlay("caption"), withText, attributes(HdrTransfer.Pq, 2.seconds))

    resolution
      .shouldBeInstanceOf<EffectResolution.Resolved>()
      .effect.fragment.merge
      ?.name shouldBe "maskedmerge"
  }

  // The opaque cells of the shared grid, each drawn straight over its fill and held to the fill's bound.
  private suspend fun assertOpaqueLandings(transfer: HdrTransfer) {
    for (cell in HdrOverlayCells.CELLS.filter { it.opacity == 1f }) {
      val exported = exportedOverFill(transfer, cell.background, overlay(cell.overlay))
      val read = tenBitCodesAt(exported.file, probeOf(exported.plan))
      assertCodes(read, cell.codes(transfer), "$transfer ${hex(cell.overlay)} opaque")
      exported.file.delete()
    }
  }

  // The translucent cells of the shared grid. The fill is black and each cell's background is an opaque overlay of
  // its own, which lands on the shared light. Every cell is held to the fill's bound, which the guard above keeps
  // inside the widest one a blend cell still tells a wrong blend apart at.
  private suspend fun assertLinearBlends(transfer: HdrTransfer) {
    for (cell in HdrOverlayCells.CELLS.filter { it.opacity < 1f }) {
      val (color, background, opacity) = cell
      val exported = exportedOverFill(transfer, BLACK, overlay(color, opacity), under = overlay(background))
      val read = tenBitCodesAt(exported.file, probeOf(exported.plan))
      val wrong =
        if (cell.isBlend) {
          ", a signal blend lands at ${cell.signalBlendCodes(transfer).toList()} and an sRGB blend at " +
            "${cell.srgbBlendCodes(transfer).toList()}"
        } else {
          ""
        }

      assertCodes(read, cell.codes(transfer), "$transfer ${hex(color)} over ${hex(background)} at $opacity", wrong)
      exported.file.delete()
    }
  }

  // The fade is read on the output frames a quarter and three quarters of the way up, where the opacity the shared
  // sampler answers is neither end of the ramp. Each read opens just ahead of its frame, so it lands on that frame.
  private suspend fun assertFadeLandings(transfer: HdrTransfer) {
    val fading = overlay(WHITE, animation = fade(inDuration = RAMP))
    val exported = exportedOverFill(transfer, BLACK, fading, under = overlay(MID_GREY))
    val span = TimeRange.of(Duration.ZERO, exported.plan.duration)

    val rate = exported.plan.output.frameRate
    val frames = (RAMP.toDouble(DurationUnit.SECONDS) * rate.toDouble()).toInt()

    for (index in listOf(frames / 4, frames * 3 / 4)) {
      val opacity = fading.frameAt(frameTime(index, rate), span).shouldNotBeNull().opacity
      val read = tenBitCodesAt(exported.file, probeOf(exported.plan), opensOn(index, exported.plan))
      val expected = HdrOverlayCells.Cell(WHITE, MID_GREY, opacity).codes(transfer)
      assertCodes(read, expected, "$transfer fade on frame $index, opacity $opacity")
    }

    exported.file.delete()
  }

  private fun assertCodes(
    read: IntArray,
    expected: IntArray,
    what: String,
    wrong: String = "",
  ) {
    withClue("$what read ${read.toList()}, expected ${expected.toList()}$wrong") {
      read.indices.all { abs(read[it] - expected[it]) <= CODE_TOLERANCE }.shouldBeTrue()
    }
  }

  // The overlay's centre, which sits inside the top letterbox bar on the fixture's portrait frame.
  private fun probeOf(plan: ExportPlan): Pair<Int, Int> {
    val span = TimeRange.of(Duration.ZERO, plan.duration)
    val spec = overlay(WHITE)
    val rect = drawnRect(spec, plan.output.size, span, Duration.ZERO)
    val content = containedRect(FIXTURE_SIZE, plan.output.size)
    withClue("the overlay at $rect is not inside the bar above $content") { (rect.bottom < content.top).shouldBeTrue() }
    return centreOf(rect, plan.output.size)
  }

  private suspend fun exportedOverFill(
    transfer: HdrTransfer,
    fill: Int,
    overlay: ImageOverlay,
    under: ImageOverlay? = null,
  ): ExportedOverlay {
    val source = if (transfer == HdrTransfer.Pq) fixture.hdr else fixture.hdrHlg
    val output = File.createTempFile("filmstrip-hdr-overlay", ".mp4").also { it.delete() }
    val composition =
      compositionOf {
        track { clip(MediaSource.of(source.absolutePath)) }
        effects {
          crop(AspectRatio.Portrait, fit = Fit.Contain)
          under?.let { add(it) }
          add(overlay)
        }
        fill(Fill.Solid(fill))
      }
    val plan =
      when (val verdict = fixture.filmstrip.plan(composition, COLOR_READ_HDR_SPEC)) {
        is Verdict.Capable -> verdict.plan
        is Verdict.Degraded -> verdict.plan
        is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
      }
    val statuses = fixture.filmstrip.export(plan, MediaSink.of(output.absolutePath)).toList()
    val finished = statuses.last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()
    return ExportedOverlay(output, plan)
  }

  private fun HdrOverlayCells.Cell.isColored(): Boolean =
    channelsOf(overlay).let { (red, green, blue) -> red != green || green != blue }

  private fun hex(color: Int): String = color.toUInt().toString(16)

  private companion object {
    // Doubles the overlay over the ramp, so the middle of it is drawn at one and a half times.
    val GROW = OverlayAnimation { time -> OverlayFrame(scale = 1f + (time.elapsed / RAMP).toFloat().coerceIn(0f, 1f)) }
  }
}
