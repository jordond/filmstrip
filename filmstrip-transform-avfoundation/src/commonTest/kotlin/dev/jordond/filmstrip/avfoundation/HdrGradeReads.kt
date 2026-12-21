package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.HDR_REFERENCE_WHITE_NITS
import dev.jordond.filmstrip.color.HLG_NOMINAL_PEAK_NITS
import dev.jordond.filmstrip.color.hlgDisplayNitsFromScene
import dev.jordond.filmstrip.color.hlgSceneFromDisplayNits
import dev.jordond.filmstrip.edit.EffectsBuilder
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.ColorMatrix
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.contrast
import dev.jordond.filmstrip.effects.color.then
import dev.jordond.filmstrip.effects.color.transformNits
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFStringRef
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGColorSpaceExtendedLinearITUR_2020
import platform.CoreGraphics.kCGColorSpaceITUR_2100_HLG
import platform.CoreImage.CIColor
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIFormatRGBAf
import platform.Foundation.NSFileManager
import kotlin.math.abs

@OptIn(ExperimentalForeignApi::class)
internal suspend fun Filmstrip.exportedGradeLight(
  source: String,
  at: String? = null,
  grade: EffectsBuilder.() -> Unit,
): List<Float> {
  val composition =
    compositionOf {
      clip(MediaSource.ofPath(source))
      effects(grade)
    }
  val spec = ExportSpec(heightPx = 720, hdr = HdrMode.KeepHdr, videoRate = VideoRate.Fixed(COLOR_READ_BITRATE))
  val plan =
    when (val verdict = plan(composition, spec)) {
      is Verdict.Capable -> verdict.plan
      is Verdict.Degraded -> verdict.plan
      is Verdict.Incapable -> error("refused: ${verdict.reasons.joinToString { it.message }}")
    }

  val finished = withContext(Dispatchers.Default) { export(plan, MediaSink.Temporary).toList() }.last()
  if (finished is ExportStatus.Failure) error("export failed: ${finished.error.message}")
  val path =
    finished
      .shouldBeInstanceOf<ExportStatus.Success>()
      .output
      .shouldBeInstanceOf<MediaOutput.File>()
      .path

  try {
    val frame = hdrFrameOf(path) ?: error("could not decode a frame of the export${at?.let { " at $it" }.orEmpty()}")
    return frame.nitsAt(GRADE_CENTRE, GRADE_CENTRE)
  } finally {
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  }
}

internal suspend fun Filmstrip.assertSofterContrastPivots(lit: List<Float>) {
  val graded = exportedGradeLight(hdrFixture(HdrTransfer.Pq)) { contrast(SOFTER_CONTRAST) }
  val matrix = matrixOf(Contrast(SOFTER_CONTRAST))
  val expected = matrix.transformNits(lit[0], lit[1], lit[2], HdrTransfer.Pq)

  assertGraded(matrix, expected, graded, CONTRAST_DRIFT, lit, HdrTransfer.Pq)
}

internal fun assertGraded(
  matrix: ColorMatrix,
  expected: FloatArray,
  read: List<Float>,
  drift: Float,
  lit: List<Float>,
  transfer: HdrTransfer,
) {
  val channels = lit.litChannels()
  val wrongs =
    when (transfer) {
      HdrTransfer.Pq -> {
        mapOf("light" to matrix.onLight(lit))
      }
      HdrTransfer.Hlg -> {
        mapOf(
          "light" to matrix.onLight(lit),
          "HLG scene light" to matrix.onHlgScene(lit),
          "the SDR signal of Core Image's light" to matrix.transformNits(lit[0], lit[1], lit[2], transfer).toList(),
        )
      }
    }
  wrongs.forEach { (domain, wrong) ->
    val miss = channels.maxOf { abs(wrong[it] - expected[it]) / expected[it] }
    withClue(
      "the matrix run on $domain lands $miss off on ${hdrFixtureName(transfer)}, inside twice the $drift bound",
    ) {
      (miss > 2 * drift).shouldBeTrue()
    }
  }

  channels.forEach { channel ->
    withClue(
      "channel $channel read ${read[channel]} nits and the reading asks for ${expected[channel]}, off by " +
        "${read[channel] / expected[channel]}: read $read, expected ${expected.toList()}, from $lit at identity",
    ) {
      (abs(read[channel] - expected[channel]) <= expected[channel] * drift).shouldBeTrue()
    }
  }
}

internal fun List<Float>.litChannels(): List<Int> {
  val floor = maxOf(FLOOR_NITS, (maxOrNull() ?: 0f) * FLOOR_FRACTION)

  return indices.filter { this[it] >= floor }.also {
    withClue("every channel of the reference frame read as black, so nothing was measured") {
      it.isNotEmpty().shouldBeTrue()
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun hlgCodesOfNits(nits: List<Float>): List<Float> =
  convertedColor(
    nits.map {
      it / HDR_DISPLAY_UNIT_NITS
    },
    kCGColorSpaceExtendedLinearITUR_2020,
    kCGColorSpaceITUR_2100_HLG,
  )

@OptIn(ExperimentalForeignApi::class)
internal fun nitsOfHlgCodes(codes: List<Float>): List<Float> =
  convertedColor(codes, kCGColorSpaceITUR_2100_HLG, kCGColorSpaceExtendedLinearITUR_2020).map {
    it * HDR_DISPLAY_UNIT_NITS
  }

@OptIn(ExperimentalForeignApi::class)
private fun convertedColor(
  rgb: List<Float>,
  from: CFStringRef?,
  to: CFStringRef?,
): List<Float> {
  val source = CGColorSpaceCreateWithName(from)
  val target = CGColorSpaceCreateWithName(to)
  try {
    val color =
      checkNotNull(
        CIColor.colorWithRed(
          rgb[0].toDouble(),
          rgb[1].toDouble(),
          rgb[2].toDouble(),
          alpha = 1.0,
          colorSpace = source,
        ),
      ) { "no color in $source" }
    val pixel = FloatArray(PIXEL_CHANNELS)
    pixel.usePinned { pinned ->
      CIContext().render(
        CIImage(color = color).imageByCroppingToRect(CGRectMake(0.0, 0.0, 1.0, 1.0)),
        toBitmap = pinned.addressOf(0),
        rowBytes = (PIXEL_CHANNELS * Float.SIZE_BYTES).toLong(),
        bounds = CGRectMake(0.0, 0.0, 1.0, 1.0),
        format = kCIFormatRGBAf,
        colorSpace = target,
      )
    }
    return pixel.take(3)
  } finally {
    CGColorSpaceRelease(source)
    CGColorSpaceRelease(target)
  }
}

private const val PIXEL_CHANNELS = 4

internal fun matrixOf(vararg specs: EffectSpec): ColorMatrix =
  specs.fold(ColorMatrix.Identity) { folded, spec ->
    folded.then(checkNotNull(colorMatrixOf(spec)) { "${spec.id} is not a color matrix" })
  }

private fun ColorMatrix.onLight(lit: List<Float>): List<Float> {
  val (r, g, b) = lit
  val white = HDR_REFERENCE_WHITE_NITS

  return listOf(
    rr * r + rg * g + rb * b + rBias * white,
    gr * r + gg * g + gb * b + gBias * white,
    br * r + bg * g + bb * b + bBias * white,
  )
}

private fun ColorMatrix.onHlgScene(lit: List<Float>): List<Float> {
  val (r, g, b) = lit.map { hlgSceneFromDisplayNits(it) * HLG_NOMINAL_PEAK_NITS }

  return transformNits(r, g, b, HdrTransfer.Hlg).map { hlgDisplayNitsFromScene(it / HLG_NOMINAL_PEAK_NITS) }
}

private const val GRADE_CENTRE = 0.5f

internal const val SOFTER_CONTRAST = 0.7f

private const val CONTRAST_DRIFT = 0.04f

internal const val FLOOR_NITS = 20f
private const val FLOOR_FRACTION = 0.3f
