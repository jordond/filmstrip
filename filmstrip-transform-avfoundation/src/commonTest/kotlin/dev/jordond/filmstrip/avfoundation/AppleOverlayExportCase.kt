package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the Apple overlay export suites share: the compositions they export, and the readers that pick a
 * colour out of an exported frame.
 */
@OptIn(ExperimentalForeignApi::class)
abstract class AppleOverlayExportCase {
  internal val filmstrip = Filmstrip { avFoundationBackend() }

  // The fill lands in the buffer as its own codes, so this is how the probe reads it back.
  internal val tealDrawn = TEAL.asBufferCodes().inProbeCodes()

  /**
   * Exports [portrait] letterboxed into a landscape frame over a solid fill, with the overlays given.
   *
   * [overlay] goes on the composition and [clipOverlay] on the clip. The clip opens at [start], which
   * leaves a gap before it when that is past zero. With [cropped] false no crop runs, so the output
   * keeps the clip's own shape and has no bars.
   */
  internal suspend fun letterboxed(
    portrait: String,
    name: String,
    overlay: ImageOverlay? = null,
    clipOverlay: ImageOverlay? = null,
    start: Duration = Duration.ZERO,
    cropped: Boolean = true,
  ): Letterbox {
    val composition =
      compositionOf {
        track {
          clip(MediaSource.of(portrait)) {
            trim(Duration.ZERO, LETTERBOX_CLIP)
            if (clipOverlay != null) effects { add(clipOverlay) }
          }
          startAt(start)
        }
        fill(Fill.Solid(TEAL.toArgb()))
        effects {
          if (cropped) crop(AspectRatio.Landscape, Fit.Contain)
          if (overlay != null) add(overlay)
        }
      }
    val output = temporaryPath(name)
    val size =
      exported(composition, SPEC, output)
        .info.video
        .shouldNotBeNull()
        .displaySize
    val source = frameOf(portrait)
    return Letterbox(output, size, source.width.toFloat() / source.height * size.height / size.width)
  }

  /**
   * A letterboxed export, where [picture] is the share of the output's width the clip covers.
   */
  internal class Letterbox(
    val path: String,
    val size: Size,
    val picture: Float,
  ) {
    val bar: Float get() = (1f - picture) / 2f
  }

  internal val NormalizedRect.middleY: Float get() = (top + bottom) / 2f

  internal fun watermark(animation: OverlayAnimation?) =
    ImageOverlay(ImageSource.ofBytes(RED_PNG), Corner.TopStart, animation = animation)

  internal suspend fun exported(
    composition: Composition,
    spec: ExportSpec,
    output: String,
  ): ExportStatus.Success =
    withContext(Dispatchers.Default) {
      val statuses = filmstrip.export(composition, spec, MediaSink.of(output)).toList()
      when (val finished = statuses.last()) {
        is ExportStatus.Failure -> error(finished.error.message)
        else -> finished.shouldBeInstanceOf<ExportStatus.Success>()
      }
    }

  internal fun temporaryPath(name: String): String = TestScratch.directory + "filmstrip-apple-$name.mp4"

  internal fun remove(path: String) {
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  }

  internal companion object {
    const val LANDSCAPE = "apple_export_a.mp4"
    const val PORTRAIT = "apple_export_portrait.mp4"
    const val BLACK = 0xFF000000.toInt()
    val TIMEOUT = 2.seconds * 60

    val SPEC = ExportSpec(heightPx = 180)
    val OUTPUT = Size(320, 180)
    val RASTER = Size(4, 2)
    val CLIP = 2.seconds
    val SPAN = TimeRange.of(Duration.ZERO, CLIP)
    val RAMP = 2.seconds
    val RAMP_POINTS = listOf(500.milliseconds, 1_500.milliseconds)
    val LETTERBOX_CLIP = 1.seconds
    val MIDDLE = LETTERBOX_CLIP / 2
    val GAP = 1.seconds
    const val HALF = 0.5f
    const val QUARTER = 0.25f
    const val CLIP_BADGE_SCALE = 0.5f

    // The fill the letterbox cases paint.
    val TEAL = Triple(0x11, 0xC2, 0xAA)

    // A four by two opaque red PNG. Not square, so a watermark's height following the image's own
    // aspect is exercised.
    val RED_PNG =
      (
        "89504e470d0a1a0a0000000d4948445200000004000000020806000000" +
          "7fa87d630000001249444154789c63f8cfc0f01f1933a00b00000f210ff1" +
          "0437c69f0000000049454e44ae426082"
      ).decodeHex()

    fun String.decodeHex(): ByteArray =
      ByteArray(length / 2) { index ->
        ((this[index * 2].digitToInt(HEX) shl 4) or this[index * 2 + 1].digitToInt(HEX)).toByte()
      }

    const val HEX = 16
  }
}

// The color the overlay export tests draw their badges in.
internal val RED = Triple(0xFF, 0x00, 0x00)
