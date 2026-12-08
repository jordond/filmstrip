@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.pictureSrgbCodes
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
import dev.jordond.filmstrip.media.blobOf
import dev.jordond.filmstrip.media.createImageBitmap
import dev.jordond.filmstrip.picture.pictureColorFromDecodedCicp
import dev.jordond.filmstrip.test.JxlPicture
import dev.jordond.filmstrip.test.JxlPictures
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportEngine
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.await
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.test.Test

class BrowserOverlayJxlMediaTest {
  @Test
  fun anOrientedJxlExportsUprightAndAP3OneExportsItsConvertedCodes() =
    runTest {
      if (!decodesJxl()) return@runTest
      val turned = exportedBadge(JxlPictures.ORIENTATION_6)
      withClue("the red half is above the blue half") {
        assertReads(encodedAs(RED), turned.read(0.5, QUARTER), "the top half", OverlayPixels.ENCODED_TOLERANCE)
        assertReads(
          encodedAs(BLUE),
          turned.read(0.5, 1.0 - QUARTER),
          "the bottom half",
          OverlayPixels.ENCODED_TOLERANCE,
        )
      }

      val p3 = exportedBadge(JxlPictures.DISPLAY_P3)
      val color = pictureColorFromDecodedCicp(P3_PRIMARIES, SRGB_TRANSFER, 0, true)
      val expected = pictureSrgbCodes(color, intArrayOf(P3_ARGB)).single()
      assertReads(rgbOf(expected), p3.read(0.5, 0.5), "the P3 flat", OverlayPixels.ENCODED_TOLERANCE)
    }

  private suspend fun encodedAs(color: Rgb): Rgb {
    val clip =
      makeClip(width = WIDTH, height = HEIGHT, frames = FRAMES, frameRate = FrameRate.of(FRAME_RATE), color = color)
    val plain =
      Composition(tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(clip))))), audio = AudioSpec.Remove)
    return exported(plain).last().around(0.5, 0.5)
  }

  private suspend fun decodesJxl(): Boolean =
    runCatching { createImageBitmap(blobOf(JxlPictures.SRGB.bytes(), "image/jxl"), JsOptions().build()).await() }
      .isSuccess

  private suspend fun exportedBadge(jxl: JxlPicture): BadgeFrame {
    val badge = ImageOverlay(ImageSource.ofBytes(jxl.bytes()), Corner.TopStart, scale = BADGE_SCALE)
    val frame = exported(compositionOf(badge)).last()
    val frameSize = Size(frame.width, frame.height)
    val shown = if (jxl == JxlPictures.ORIENTATION_6) Size(jxl.height, jxl.width) else Size(jxl.width, jxl.height)
    return BadgeFrame(frame, badge.placedOn(frameSize, shown).rectOn(frameSize))
  }

  private class BadgeFrame(
    val frame: OutputFrame,
    val rect: dev.jordond.filmstrip.geometry.NormalizedRect,
  ) {
    fun read(
      x: Double,
      y: Double,
    ): Rgb = frame.around(rect.left + rect.width * x, rect.top + rect.height * y)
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
    const val BADGE_SCALE = 0.15f
    const val QUARTER = 0.2
    const val P3_PRIMARIES = 12
    const val SRGB_TRANSFER = 13
    const val P3_ARGB = 0xFFC13F20.toInt()
    val RED = Rgb(255, 0, 0)
    val BLUE = Rgb(0, 0, 255)
    val SPEC = ExportSpec(videoCodec = VideoCodec.H264, frameRate = FrameRate.of(FRAME_RATE))
  }
}
