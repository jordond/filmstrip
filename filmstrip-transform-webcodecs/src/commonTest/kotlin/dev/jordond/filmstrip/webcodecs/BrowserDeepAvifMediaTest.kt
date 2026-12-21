package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ycbcrToRgb
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.test.DeepAvifPictures
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportEngine
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration

class BrowserDeepAvifMediaTest {
  @Test
  fun aDeepAvifPreviewsAtTheEvaluatorsCodesAndExportsTheSame() =
    runTest {
      for (avif in listOf(DeepAvifPictures.Q420_10, DeepAvifPictures.IROT, DeepAvifPictures.IMIR)) {
        val badge = ImageOverlay(ImageSource.ofBytes(avif.bytes()), Corner.TopStart, scale = BADGE_SCALE)
        val composition = compositionOf(badge)
        val exported = exported(composition).last()
        val rect =
          badge.placedOn(Size(exported.width, exported.height), Size(avif.width, avif.height)).rectOn(
            Size(exported.width, exported.height),
          )
        val resolved = engine().resolve(composition, SPEC).shouldBeInstanceOf<ResolveResult.Resolved>().composition
        val preview = resolved.toBrowserPreview(composition)
        try {
          val shown =
            withClue("${avif.name} drew no preview frame") { preview.frameAt(Duration.ZERO).shouldNotBeNull() }
          val coding = pictureYcbcrCoding(avif.bytes()).shouldNotBeNull()
          avif.quadrants.forEachIndexed { index, quadrant ->
            val x = rect.left + rect.width * (2 * (index % 2) + 1) / 4.0
            val y = rect.top + rect.height * (2 * (index / 2) + 1) / 4.0
            val expected =
              ycbcrToRgb(coding.reading, quadrant.y, quadrant.cb, quadrant.cr, avif.bitDepth, coding.fullRange)
            val offset = ((y * shown.size.height).toInt() * shown.size.width + (x * shown.size.width).toInt()) * RGBA
            val previewed = IntArray(RGB) { shown.pixels[offset + it].toInt() and BYTE }
            val read = exported.around(x, y)

            withClue("${avif.name} quadrant $index previewed ${previewed.toList()}") {
              (0 until RGB).all { abs(previewed[it] - (expected[it] * MAX_CODE).roundToInt()) <= 1 } shouldBe true
            }
            assertReads(
              Rgb(previewed[0], previewed[1], previewed[2]),
              read,
              "${avif.name} quadrant $index export",
              OverlayPixels.ENCODED_TOLERANCE,
            )
          }
        } finally {
          preview.release()
        }
      }
    }

  private suspend fun compositionOf(badge: ImageOverlay): Composition {
    val clip =
      makeClip(width = WIDTH, height = HEIGHT, frames = FRAMES, frameRate = FrameRate.of(FRAME_RATE), color = Rgb.Blue)
    return Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(clip))))),
      effects = listOf(badge),
      audio = AudioSpec.Remove,
    )
  }

  private suspend fun exported(composition: Composition): List<OutputFrame> {
    val engine = engine()
    val plan =
      when (val verdict = engine.plan(composition, SPEC)) {
        is Verdict.Capable -> verdict.plan
        is Verdict.Degraded -> verdict.plan
        is Verdict.Incapable -> throw AssertionError("the plan was refused: ${verdict.reasons.map { it.message }}")
      }
    val statuses = engine.export(plan, MediaSink.Uri("")).toList()
    statuses.filterIsInstance<ExportStatus.Failure>().firstOrNull()?.let {
      throw AssertionError("the export failed: ${it.error.message}")
    }
    val success = (statuses.filterIsInstance<ExportStatus.Success>().singleOrNull()).shouldNotBeNull()
    return decodeFrames(MediaSource.Uri(success.output.shouldBeInstanceOf<MediaOutput.ObjectUrl>().url))
  }

  private fun engine(): BrowserExportEngine =
    webCodecsExportEngine(
      components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      prober = BrowserProber(),
    )

  private companion object {
    const val WIDTH = 256
    const val HEIGHT = 128
    const val FRAME_RATE = 25
    const val FRAMES = 6
    const val BADGE_SCALE = 0.5f
    const val RGB = 3
    const val RGBA = 4
    const val BYTE = 0xFF
    const val MAX_CODE = 255.0
    val SPEC = ExportSpec(videoCodec = VideoCodec.H264, frameRate = FrameRate.of(FRAME_RATE))
  }
}
