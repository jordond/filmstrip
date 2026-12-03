package dev.jordond.filmstrip.ffmpeg.hdr

import dev.jordond.filmstrip.color.brightnessDisplayGain
import dev.jordond.filmstrip.color.brightnessSceneGain
import dev.jordond.filmstrip.color.hlgSignalFromScene
import dev.jordond.filmstrip.color.nitsFromPqSignal
import dev.jordond.filmstrip.color.pqSignalFromNits
import dev.jordond.filmstrip.color.sceneFromHlgSignal
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.color.vignetteGain
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.color.Saturation
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.transformHlgCodes
import dev.jordond.filmstrip.effects.spatial.GaussianBlur
import dev.jordond.filmstrip.effects.spatial.Vignette
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BRIGHTER
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.CODE_TOLERANCE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.HALF
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FLATTENING
import dev.jordond.filmstrip.ffmpeg.support.FLATTENING_ALIKE
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.Plane
import dev.jordond.filmstrip.ffmpeg.support.authoredSignal
import dev.jordond.filmstrip.ffmpeg.support.flatteningWrongs
import dev.jordond.filmstrip.ffmpeg.support.mapChannels
import dev.jordond.filmstrip.ffmpeg.support.pqGraded
import dev.jordond.filmstrip.ffmpeg.support.signalGraded
import dev.jordond.filmstrip.ffmpeg.support.sourceSize
import dev.jordond.filmstrip.ffmpeg.support.tenBitCodesAt
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test

class FfmpegHdrEffectMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `halving brightness on a kept grade halves the light an SDR display would have shown`() =
    runTest(timeout = TIMEOUT) {
      val lit = fixture.authoredSignal()
      val dimmed = exportedHdrGrade(Brightness(HALF))

      val expected = lit.pqScaledBy(brightnessDisplayGain(HALF))
      val wrongs = mapOf("a linear gain" to lit.pqScaledBy(HALF), "the signal" to signalGraded(lit, Brightness(HALF)))

      assertGraded(dimmed, expected, lit, wrongs)
    }

  @Test
  fun `a factor above one adds light on a kept grade until the format runs out`() =
    runTest(timeout = TIMEOUT) {
      val lit = fixture.authoredSignal()
      val brightened = exportedHdrGrade(Brightness(BRIGHTER))

      val expected = lit.pqScaledBy(brightnessDisplayGain(BRIGHTER))
      val wrongs = mapOf("the signal" to signalGraded(lit, Brightness(BRIGHTER)))

      assertGraded(brightened, expected, lit, wrongs)
    }

  @Test
  fun `halving brightness on a kept HLG grade halves the light an SDR display would have shown`() =
    runTest(timeout = TIMEOUT) {
      val lit = fixture.authoredSignal(fixture.hdrHlg)
      val dimmed = exportedHdrGrade(Brightness(HALF), fixture.hdrHlg)

      val expected = lit.hlgScaledBy(brightnessSceneGain(HALF))
      val wrongs =
        mapOf(
          "the display gain" to lit.hlgScaledBy(brightnessDisplayGain(HALF)),
          "the signal" to signalGraded(lit, Brightness(HALF)),
        )

      assertGraded(dimmed, expected, lit, wrongs)
    }

  @Test
  fun `a contrast on a kept grade pivots on the light mid grey makes`() =
    runTest(timeout = TIMEOUT) {
      val lit = fixture.authoredSignal()
      val flattened = exportedHdrGrade(FLATTENING)

      val expected = pqGraded(lit, FLATTENING)

      assertGraded(flattened, expected, lit, flatteningWrongs(lit), alike = FLATTENING_ALIKE)
    }

  @Test
  fun `a contrast above one on a kept grade stretches until the format runs out`() =
    runTest(timeout = TIMEOUT) {
      val lit = fixture.authoredSignal()
      val stretched = exportedHdrGrade(Contrast(BRIGHTER))

      val expected = pqGraded(lit, Contrast(BRIGHTER))
      val wrongs = mapOf("the signal" to signalGraded(lit, Contrast(BRIGHTER)))

      assertGraded(stretched, expected, lit, wrongs)
    }

  @Test
  fun `a saturation on a kept grade mixes the SDR signal through the table`() =
    runTest(timeout = TIMEOUT) {
      val lit = fixture.authoredSignal()
      val desaturated = exportedHdrGrade(Saturation(HALF))

      val expected = pqGraded(lit, Saturation(HALF))
      val wrongs = mapOf("the signal" to signalGraded(lit, Saturation(HALF)))

      assertGraded(desaturated, expected, lit, wrongs)
    }

  @Test
  fun `a contrast on a kept HLG grade pivots on the light mid grey makes`() =
    runTest(timeout = TIMEOUT) {
      val lit = fixture.authoredSignal(fixture.hdrHlg)
      val flattened = exportedHdrGrade(Contrast(HALF), fixture.hdrHlg)

      val expected = hlgGraded(lit, Contrast(HALF))
      val wrongs = mapOf("the signal" to signalGraded(lit, Contrast(HALF)))

      assertGraded(flattened, expected, lit, wrongs)
    }

  @Test
  fun `a vignette on a kept HLG grade takes its gain on the SDR signal`() =
    runTest(timeout = TIMEOUT) {
      val lit = fixture.authoredSignal(fixture.hdrHlg)
      val vignette = Vignette(intensity = HALF, radius = 0f, softness = 0f)
      val darkened = exportedHdrGrade(vignette, fixture.hdrHlg)

      val gain = vignetteGain(CENTRE, CENTRE, 1.0, HALF.toDouble(), 0.0, 0.0).toFloat()
      val expected = lit.hlgScaledBy(brightnessSceneGain(gain))
      val wrongs =
        mapOf(
          "the display gain" to lit.hlgScaledBy(brightnessDisplayGain(gain)),
          "the signal" to signalGraded(lit, Brightness(gain)),
        )

      assertGraded(darkened, expected, lit, wrongs)
    }

  @Test
  fun `a blur on a kept grade keeps a flat patch`() =
    runTest(timeout = TIMEOUT) {
      val lit = fixture.authoredSignal()

      assertGraded(exportedHdrGrade(GaussianBlur(NARROW_SIGMA)), lit, lit, emptyMap())
    }

  private suspend fun exportedHdrGrade(
    spec: EffectSpec,
    source: File = fixture.hdr,
  ): IntArray {
    val output = File.createTempFile("filmstrip-hdr-${spec.id}", ".mp4").also { it.delete() }
    val composition =
      compositionOf {
        clip(MediaSource.ofPath(source.absolutePath))
        effects { add(spec) }
      }

    val plan =
      fixture.filmstrip
        .plan(
          composition,
          COLOR_READ_HDR_SPEC,
        ).shouldBeInstanceOf<Verdict.Capable>()
        .plan
    plan.path shouldBe ExportPath.Transcode
    val finished =
      fixture.filmstrip
        .export(plan, MediaSink.ofPath(output.absolutePath))
        .toList()
        .last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()

    val size = plan.output.size
    withClue("the grade moved the frame, so its centre is not the patch's") { size shouldBe fixture.sourceSize(source) }
    return tenBitCodesAt(output, size.width / 2 to size.height / 2).also { output.delete() }
  }

  private fun assertGraded(
    read: IntArray,
    expected: FloatArray,
    lit: FloatArray,
    wrongs: Map<String, FloatArray>,
    alike: Map<String, Set<Plane>> = emptyMap(),
  ) {
    val codes = tenBitCodesFromSignal(expected)
    Plane.entries.forEach { plane ->
      val code = codes[plane.ordinal]
      withClue("$plane read ${read[plane.ordinal]}, expected $code from ${lit.toList()} in the source") {
        (abs(read[plane.ordinal] - code) <= CODE_TOLERANCE).shouldBeTrue()
      }
    }
    wrongs.forEach { (name, wrong) ->
      val wrongCodes = tenBitCodesFromSignal(wrong)
      val named = alike[name].orEmpty()
      withClue("every plane is named alike for $name, so nothing tells it apart") {
        (named.size < Plane.entries.size).shouldBeTrue()
      }
      Plane.entries.filterNot { it in named }.forEach { plane ->
        val miss = abs(wrongCodes[plane.ordinal] - codes[plane.ordinal])
        withClue(
          "$plane: grading from $name lands $miss codes from ${codes[plane.ordinal]}, " +
            "too close for a bound of $CODE_TOLERANCE to tell apart",
        ) { (2 * CODE_TOLERANCE < miss).shouldBeTrue() }
      }
    }
  }

  private fun hlgGraded(
    lit: FloatArray,
    spec: EffectSpec,
  ): FloatArray = checkNotNull(colorMatrixOf(spec)).transformHlgCodes(lit[0], lit[1], lit[2])

  private fun FloatArray.pqScaledBy(gain: Float): FloatArray =
    mapChannels { pqSignalFromNits(nitsFromPqSignal(it) * gain) }

  private fun FloatArray.hlgScaledBy(gain: Float): FloatArray =
    mapChannels { hlgSignalFromScene(sceneFromHlgSignal(it) * gain) }

  private companion object {
    const val CENTRE = 0.5

    const val NARROW_SIGMA = 0.002f
  }
}
