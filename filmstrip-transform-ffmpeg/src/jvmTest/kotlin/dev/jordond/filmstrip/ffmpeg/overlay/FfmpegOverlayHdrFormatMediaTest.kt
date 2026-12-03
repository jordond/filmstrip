package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.picture.FfmpegPictureDecoder
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.CODE_TOLERANCE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.ExportedOverlay
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.CAPABILITIES
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.attributes
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.centreOf
import dev.jordond.filmstrip.ffmpeg.support.drawnRect
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.midGreenHeic
import dev.jordond.filmstrip.ffmpeg.support.pngOf
import dev.jordond.filmstrip.ffmpeg.support.tenBitCodesAt
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREEN
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREY
import dev.jordond.filmstrip.test.HdrOverlayCells.WHITE
import dev.jordond.filmstrip.test.OverlayPixels.hdrSourceOver
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.awt.image.BufferedImage
import java.awt.image.Raster
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class FfmpegOverlayHdrFormatMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a lossless WebP still on a kept PQ grade lands where the shared light puts its color`() =
    runTest(timeout = TIMEOUT) { assertLands("webp", listOf("-c:v", "libwebp", "-lossless", "1")) }

  @Test
  fun `a lossy WebP still on a kept PQ grade lands where the shared light puts its color`() =
    runTest(timeout = TIMEOUT) { assertLands("webp", listOf("-c:v", "libwebp", "-quality", "90")) }

  @Test
  fun `an AVIF still on a kept PQ grade lands where the shared light puts its color`() =
    runTest(timeout = TIMEOUT) { assertLands("avif", listOf("-c:v", "libaom-av1", "-still-picture", "1")) }

  @Test
  fun `a JPEG XL still on a kept PQ grade lands where the shared light puts its color`() =
    runTest(timeout = TIMEOUT) { assertLands("jxl", listOf("-c:v", "libjxl")) }

  @Test
  fun `a HEIC still on a kept PQ grade lands where the shared light puts its color`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val heic = midGreenHeic()
      withClue("the JDK decodes HEIC here, so this does not reach ffmpeg's decode") {
        ImageIO.read(heic).shouldBeNull()
      }
      val overlay = ImageOverlay(ImageSource.ofPath(heic.absolutePath), Corner.TopStart)
      val drawn = withClue("ffmpeg decodes the HEIC") { decodedCentreOrNull(heic).shouldNotBeNull() }
      val authored = AuthoredColors.channelsOf(MID_GREEN)
      withClue("ffmpeg decodes the HEIC to ${AuthoredColors.channelsOf(drawn)}, not $authored") {
        AuthoredColors
          .channelsOf(drawn)
          .zip(authored)
          .all { (read, want) -> abs(read - want) <= AuthoredColors.TOLERANCE }
          .shouldBeTrue()
      }
      resolve(overlay, HdrTransfer.Pq).shouldBeInstanceOf<EffectResolution.Resolved>()
      assertExportLands("heic", overlay, ArgbColor(drawn))
    }

  @Test
  fun `an sRGB PNG and the same picture as a lossless WebP carry the same texels onto the grade`() {
    if (!fixture.available()) return
    val texels = intArrayOf(WHITE.argb, MID_GREY.argb, MID_GREEN.argb, DODGER_BLUE, HALF_ORANGE, QUARTER_WHITE)
    val image = BufferedImage(3, 2, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, 3, 2, texels, 0, 3) }
    val png = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    val webp = encoded(png, "webp", listOf("-c:v", "libwebp", "-lossless", "1")) ?: return

    for (transfer in HdrTransfer.entries) {
      val fromJdk = mappedRaster(ImageSource.ofBytes(png), transfer)
      val fromFfmpeg = mappedRaster(ImageSource.ofPath(webp.absolutePath), transfer)
      (fromFfmpeg.width to fromFfmpeg.height) shouldBe (fromJdk.width to fromJdk.height)
      texels.indices.forEach { index ->
        val jdk = fromJdk.getPixel(index % 3, index / 3, IntArray(4))
        val ffmpeg = fromFfmpeg.getPixel(index % 3, index / 3, IntArray(4))
        withClue("$transfer texel $index read ${ffmpeg.toList()} through ffmpeg and ${jdk.toList()} through the JDK") {
          jdk.indices.all { abs(jdk[it] - ffmpeg[it]) <= 1 }.shouldBeTrue()
        }
      }
    }
    webp.delete()
  }

  @Test
  fun `a picture neither the JDK nor this ffmpeg decodes is refused on a kept grade and says so`() {
    if (!fixture.available()) return
    val garbage = ImageOverlay(ImageSource.ofBytes("not a picture".encodeToByteArray()), Corner.TopStart)

    for (transfer in HdrTransfer.entries) {
      val refused =
        withClue("$transfer draws garbage") {
          resolve(garbage, transfer).shouldBeInstanceOf<EffectResolution.Unsupported>()
        }
      withClue("$transfer: ${refused.message}") { ("ffmpeg" in refused.message).shouldBeTrue() }
    }
  }

  private suspend fun assertLands(
    extension: String,
    encode: List<String>,
  ) {
    val picture = encoded(pngOf(MID_GREEN.argb, OVERLAY_SIZE), extension, encode) ?: return
    withClue("the JDK decodes $extension here, so this does not reach ffmpeg's decode") {
      ImageIO.read(picture).shouldBeNull()
    }
    assertExportLands(extension, ImageOverlay(ImageSource.ofBytes(picture.readBytes()), Corner.TopStart))
    picture.delete()
  }

  private suspend fun assertExportLands(
    what: String,
    overlay: ImageOverlay,
    drawn: ArgbColor = ArgbColor(decodedCentreOf(overlay.image)),
  ) {
    val exported = exportedOverFill(HdrTransfer.Pq, MID_GREY, overlay)
    val read = tenBitCodesAt(exported.file, probeOf(exported.plan.output.size, exported.plan.duration))
    val expected = expectedCodes(HdrTransfer.Pq, MID_GREY, drawn)
    withClue("$what read ${read.toList()}, expected ${expected.toList()} for $drawn") {
      read.indices.all { abs(read[it] - expected[it]) <= CODE_TOLERANCE }.shouldBeTrue()
    }
    exported.file.delete()
  }

  private fun decodedCentreOf(image: ImageSource): Int {
    val bytes = image.shouldBeInstanceOf<ImageSource.Bytes>().toByteArray()
    val file = File.createTempFile("filmstrip-format", ".bin").apply { writeBytes(bytes) }
    return decodedCentre(file).also { file.delete() }
  }

  private fun mappedRaster(
    image: ImageSource,
    transfer: HdrTransfer,
  ): Raster {
    val resolved =
      resolve(
        ImageOverlay(image, Corner.TopStart),
        transfer,
      ).shouldBeInstanceOf<EffectResolution.Resolved>()
    val mapped =
      resolved.effect.fragment.auxInputs
        .first()
        .image
        .shouldBeInstanceOf<ImageSource.Bytes>()
        .toByteArray()
    return ImageIO.read(ByteArrayInputStream(mapped)).raster
  }

  private fun resolve(
    spec: EffectSpec,
    transfer: HdrTransfer,
  ): EffectResolution? =
    BuiltInEffectResolver(FfmpegPictureDecoder(hostFfmpeg))
      .resolve(spec, CAPABILITIES, attributes(transfer, 2.seconds))

  private fun expectedCodes(
    transfer: HdrTransfer,
    background: ArgbColor,
    color: ArgbColor,
  ): IntArray = tenBitCodesFromSignal(transfer.signalFromNits(hdrSourceOver(authoredHdrNits(background), color, 1f)))

  private fun probeOf(
    output: Size,
    duration: Duration,
  ): Pair<Int, Int> {
    val spec = ImageOverlay(ImageSource.ofBytes(pngOf(MID_GREEN.argb, OVERLAY_SIZE)), Corner.TopStart)
    val rect = drawnRect(spec, output, TimeRange.of(Duration.ZERO, duration), Duration.ZERO)
    return centreOf(rect, output)
  }

  private suspend fun exportedOverFill(
    transfer: HdrTransfer,
    fill: ArgbColor,
    overlay: ImageOverlay,
  ): ExportedOverlay {
    val source = if (transfer == HdrTransfer.Pq) fixture.hdr else fixture.hdrHlg
    val output = File.createTempFile("filmstrip-hdr-format", ".mp4").also { it.delete() }
    val composition =
      compositionOf {
        track { clip(MediaSource.ofPath(source.absolutePath)) }
        effects {
          crop(AspectRatio.Portrait, fit = Fit.Contain)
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
    val finished =
      fixture.filmstrip
        .export(plan, MediaSink.ofPath(output.absolutePath))
        .toList()
        .last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()
    return ExportedOverlay(output, plan)
  }

  private companion object {
    const val DODGER_BLUE = 0xFF1E90FF.toInt()
    const val HALF_ORANGE = 0x80FF8020.toInt()
    const val QUARTER_WHITE = 0x40FFFFFF
  }
}

internal fun encoded(
  png: ByteArray,
  extension: String,
  encode: List<String>,
): File? {
  val source = File.createTempFile("filmstrip-format", ".png").apply { writeBytes(png) }
  val target = File.createTempFile("filmstrip-format", ".$extension").also { it.delete() }
  val process =
    ProcessBuilder(
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error", "-i", source.absolutePath) + encode +
        listOf("-frames:v", "1", target.absolutePath),
    ).redirectErrorStream(true).start()
  process.inputStream.readAllBytes()
  val code = process.waitFor()
  source.delete()
  return target.takeIf { code == 0 && it.length() > 0 }
}

private fun decodedCentreOrNull(picture: File): Int? {
  val process =
    ProcessBuilder(
      hostFfmpeg,
      "-hide_banner",
      "-loglevel",
      "error",
      "-i",
      picture.absolutePath,
      "-frames:v",
      "1",
      "-vf",
      "format=rgba,crop=1:1:iw/2:ih/2",
      "-f",
      "rawvideo",
      "-pix_fmt",
      "rgba",
      "-",
    ).start()
  val texel = process.inputStream.readAllBytes()
  process.errorStream.readAllBytes()
  if (process.waitFor() != 0 || texel.size != 4) return null
  val (red, green, blue, alpha) = texel.map { it.toInt() and 0xFF }
  return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
}

private fun decodedCentre(picture: File): Int =
  checkNotNull(decodedCentreOrNull(picture)) { "ffmpeg decoded nothing from $picture" }
