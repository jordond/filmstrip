package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.pictureLight
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.unreadMatrix
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
import dev.jordond.filmstrip.picture.heif.heifWithExplicitCodestreamColor
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.test.AppleDisplayP3
import dev.jordond.filmstrip.test.AppleStillSamples
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.AvifPicture
import dev.jordond.filmstrip.test.CicpTag
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.HdrOverlayCells
import dev.jordond.filmstrip.test.HeicIdentityPictures
import dev.jordond.filmstrip.test.IccPictures
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.flow.toList
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.create
import platform.Foundation.writeToFile
import kotlin.math.abs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
abstract class AppleOverlayIccCase {
  protected val filmstrip: Filmstrip = Filmstrip { avFoundationBackend() }

  protected class Picture(
    val name: String,
    val bytes: ByteArray,
    val size: Size,
    val color: PictureColor?,
    samples: () -> List<ShortArray>,
    val texel: Int? = null,
    val fromFile: Boolean = false,
    val degradedBy: String? = null,
  ) {
    val samples: List<ShortArray> by lazy(samples)

    private val path = TestScratch.directory + "filmstrip-apple-icc-${name.replace(' ', '-')}.png"

    @OptIn(BetaInteropApi::class)
    fun badgeAt(
      corner: Corner,
      scale: Float = ImageOverlay.DEFAULT_SCALE,
    ): ImageOverlay {
      if (!fromFile) return ImageOverlay(ImageSource.ofBytes(bytes), corner, scale = scale)
      bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }.writeToFile(path, true)
      return ImageOverlay(ImageSource.ofPath(path), corner, scale = scale)
    }

    fun removeFile() {
      if (fromFile) NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }

    fun srgbCodes(): List<List<Float>> =
      samples.map { texel ->
        if (color == null) {
          List(3) { (texel[it].toInt() and SAMPLE_MASK) / EIGHT_BIT_STEP }
        } else {
          AuthoredColors.channelsOf(pictureSrgbCodes(color, texel).single()).map { it.toFloat() }
        }
      }

    fun hdrCodes(transfer: HdrTransfer): List<List<Int>> {
      if (color == null &&
        texel != null
      ) {
        return listOf(HdrOverlayCells.Cell(ArgbColor(texel), BAR, 1f).codes(transfer).toList())
      }
      return samples.map { texel ->
        val light = pictureLight(color, texel)
        val nits = OverlayPixels.hdrSourceOver(authoredHdrNits(BAR), light.copyOf(3), light[3])
        tenBitCodesFromSignal(transfer.signalFromNits(nits)).toList()
      }
    }

    override fun toString(): String = name
  }

  protected fun List<Int>.within(
    read: List<Int>,
    tolerance: Int,
  ): Boolean = indices.all { abs(this[it] - read[it]) <= tolerance }

  protected companion object {
    val TIMEOUT = 5.minutes

    const val PORTRAIT = "apple_export_portrait.mp4"

    val CLIP = 1.seconds
    val SDR = ExportSpec(heightPx = 180, videoRate = VideoRate.Fixed(COLOR_READ_BITRATE))
    val HDR = ExportSpec(heightPx = 720, hdr = HdrMode.KeepHdr, videoRate = VideoRate.Fixed(COLOR_READ_BITRATE))

    const val CHANNEL_DRIFT = 6
    const val FULL_SCALE = 255f
    const val SAMPLE_MASK = 0xFFFF
    const val EIGHT_BIT_STEP = 257f
    const val ALPHA_SHIFT = 24

    val BAR = AuthoredColors.MID_GREY
    const val RED = 0xFFFF0000.toInt()
    const val P3_RED_NAME = "Display P3 red"

    const val DARK_GREY = 0xFF101010.toInt()
    val SRGB_BY_DESIGN = setOf(IccPictures.SRGB.name, IccPictures.LUT_SRGB.name)

    const val SMALL_SCALE = 0.05f

    const val DRAWN_TOLERANCE = 0.1f

    const val BT709_PRIMARIES = 1
    const val SRGB_TRANSFER = 13
    const val SMPTE_240M = 7
    const val EIGHT_BITS = 8

    val CORNERS = listOf(Corner.TopStart, Corner.TopEnd, Corner.BottomStart, Corner.BottomEnd)
    val RASTER = ICC_RASTER

    val STILL = Size(1, 1)

    fun painted(
      name: String,
      texel: Int,
      bytes: ByteArray,
      fromFile: Boolean = false,
      color: PictureColor? = pictureColor(bytes),
    ): Picture {
      val codes = AuthoredColors.channelsOf(texel) + (texel ushr ALPHA_SHIFT)
      val samples = ShortArray(codes.size) { (codes[it] * EIGHT_BIT_STEP.toInt()).toShort() }
      return Picture(name, bytes, RASTER, color, { listOf(samples) }, texel, fromFile)
    }

    val ENCODED_TYPES = listOf("public.heic", "public.jpeg")

    val ENCODED: List<Picture> by lazy {
      ENCODED_TYPES.mapNotNull { type ->
        encodedDisplayP3(type)?.let { bytes ->
          painted("Display P3 $type", P3_TEXEL, bytes, color = AppleDisplayP3.color())
        }
      }
    }

    val ICC_TAGGED: List<Picture> by lazy {
      IccPictures.ALL.map { picture ->
        val texel = if (picture == IccPictures.GREY) DARK_GREY else picture.texel
        painted(
          picture.name,
          texel,
          OverlayPixels.pngOf(RASTER, texel, picture.profile),
          fromFile = picture == IccPictures.DISPLAY_P3,
        )
      } + painted(P3_RED_NAME, RED, OverlayPixels.pngOf(RASTER, RED, IccPictures.DISPLAY_P3.profile)) + ENCODED
    }

    val PNGS = listOf(ColorPictures.CICP_DISPLAY_P3, ColorPictures.CICP_LINEAR, ColorPictures.GAMMA_DISPLAY_P3)

    val DESCRIBED: List<Picture> by lazy {
      PNGS.map { painted(it.name, it.texel, it.pngOf(RASTER)) } +
        ColorPictures.HDR_PNGS.map { picture ->
          val bytes = picture.pngOf(RASTER)
          val samples = ShortArray(picture.texel.size) { picture.texel[it].toShort() }
          Picture(picture.name, bytes, RASTER, pictureColor(bytes), { listOf(samples) })
        } +
        ColorPictures.EXPORT_REPRESENTATIVES.map { still ->
          val bytes = still.bytes()
          val name = if (still is AvifPicture) "AVIF ${still.name}" else still.name
          Picture(name, bytes, STILL, pictureColor(bytes), { AppleStillSamples.of(still, imageIoRead(bytes)) })
        } +
        ColorPictures.HEIC_NCLX_BT709_FULL.let { still ->
          val bytes = still.gridBytes()
          val samples = { AppleStillSamples.of(still, imageIoRead(bytes)) }
          Picture("${still.name} grid", bytes, STILL, pictureColor(bytes), samples)
        }
    }

    val SMPTE_240M_NCLX = CicpTag(BT709_PRIMARIES, SRGB_TRANSFER, SMPTE_240M, true)

    val LANDED: List<Picture> by lazy {
      listOf(
        HeicIdentityPictures.bytes(SMPTE_240M_NCLX).let { bytes ->
          val samples = AppleStillSamples.evaluated(SMPTE_240M_NCLX, EIGHT_BITS, HeicIdentityPictures.YCBCR)
          Picture("4:4:4 HEIC nclx SMPTE 240M matrix", bytes, STILL, pictureColor(bytes), { listOf(samples) })
        },
        AppleStillSamples.UNREAD_MATRIX.let { still ->
          val bytes = still.bytes()
          val landed = AppleStillSamples.decoderMatrix(checkNotNull(still.nclx), unsubsampled = false, EIGHT_BITS)
          val samples = { AppleStillSamples.landed(still) }
          val degradedBy = unreadMatrix(checkNotNull(landed)).message
          Picture(still.name, bytes, STILL, pictureColor(bytes), samples, degradedBy = degradedBy)
        },
      )
    }

    val PICTURES: List<Picture> by lazy {
      listOf(
        painted(
          "untagged",
          AuthoredColors.MID_GREEN.argb,
          OverlayPixels.pngOf(RASTER, AuthoredColors.MID_GREEN.argb, null),
        ),
      ) +
        ICC_TAGGED + DESCRIBED + LANDED
    }
  }
}

internal fun encodedDisplayP3(type: String): ByteArray? = AppleDisplayP3.picture(type, ICC_RASTER, P3_TEXEL)

internal fun imageIoWrites(type: String): Boolean = encodedDisplayP3(type) != null

internal const val P3_TEXEL = 0xFFC08040.toInt()

private val ICC_RASTER = Size(4, 2)

internal fun imageIoRead(bytes: ByteArray): ShortArray =
  AppleStillSamples.imageIoRead(heifWithExplicitCodestreamColor(bytes).shouldBeInstanceOf<UnturnedHeif.Handed>().bytes)
