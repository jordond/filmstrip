package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.color.pictureLight
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effects.color.createCodeSpace
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRef
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.kCGColorSpaceITUR_2100_HLG
import platform.CoreGraphics.kCGColorSpaceITUR_2100_PQ
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage

internal class OverlayPixels(
  val held: HeldCodes,
  readColor: () -> PictureColor? = { null },
  val reader: () -> CIContext? = { codeReader },
  val limits: List<Degradation> = emptyList(),
  private val bandTexels: Int = BAND_TEXELS,
  private val ceiling: Long = PICTURE_PEAK_CEILING,
  val orientation: PictureOrientation = PictureOrientation.Normal,
  val crop: PictureCrop? = null,
) {
  val codes: CIImage = held.image.cropped(crop).oriented(orientation)

  val size: Size = orientation.orientedSize(crop?.size ?: held.image.pixelSize())

  /**
   * How the picture describes the color of its stored samples, or null when it is untagged.
   */
  val color: PictureColor? by lazy(readColor)

  private var srgb: Lazy<Result<CIImage>> = srgbForm()

  private var graded: Map<HdrTransfer, Lazy<Result<CIImage?>>> = gradedForms()

  private fun srgbForm(): Lazy<Result<CIImage>> = lazy { refusable { color?.let { inSrgbCodes(it) } ?: codes } }

  private fun gradedForms(): Map<HdrTransfer, Lazy<Result<CIImage?>>> =
    HdrTransfer.entries.associateWith { transfer -> lazy { refusable { inPictureLight(transfer) } } }

  /**
   * Lets go of every float image made so far, so the next frame that needs one makes it again.
   *
   * An image a frame already holds stays valid until Core Image is done with it.
   */
  fun dropFloats() {
    srgb = srgbForm()
    graded = gradedForms()
  }

  /**
   * The image to draw onto a frame written in [colorSpace] with [transfer], or with none when the
   * frame is SDR.
   *
   * Each image is built the first time a frame asks for it. When the samples cannot be read back, a frame of either
   * kind draws the stored codes as they are. When only the transfer's space cannot be named, an HDR frame draws the
   * picture the way an SDR frame does.
   *
   * @throws PictureTooLargeToDraw When the image this frame needs makes floats for a picture past [ceiling].
   */
  fun enteringFrame(
    transfer: HdrTransfer?,
    colorSpace: ColorSpace,
  ): CIImage =
    transfer?.let { graded.getValue(it).value.getOrThrow() }
      ?: srgb.value.getOrThrow().taggedWithCodesOf(colorSpace)

  private inline fun <T> refusable(make: () -> T): Result<T> =
    try {
      Result.success(make())
    } catch (refused: PictureTooLargeToDraw) {
      Result.failure(refused)
    }

  private fun heldFloats(): PremultipliedFloats {
    val width = size.width.toLong()
    val height = size.height.toLong()
    val peak = drawnPeakBytes(width, height, held.bytes, bandTexels)
    if (peak == null || peak > ceiling) throw PictureTooLargeToDraw(tooLargeToDraw(width, height, ceiling))
    return PremultipliedFloats(size, ceiling)
  }

  @OptIn(ExperimentalForeignApi::class)
  private fun inSrgbCodes(color: PictureColor): CIImage? {
    val bands = reader()?.let { StoredBands(codes, size, it, bandTexels) } ?: return null
    val premultiplied = FloatArray(bands.rows * size.width * TEXEL_FLOATS)
    var floats: PremultipliedFloats? = null
    var row = 0
    while (row < size.height) {
      val samples = bands.read(row)
      val drawn = pictureSrgbCodes(color, samples)
      val made = floats
      if (made == null && samples.isEightBit() && drawn contentEquals pictureSrgbCodes(null, samples)) {
        row += drawn.size / size.width
        continue
      }
      val into = made ?: heldFloats().also { floats = it }
      if (made == null && row > 0) {
        row = 0
        continue
      }
      drawn.premultipliedInto(premultiplied)
      into.write(row, premultiplied, drawn.size * TEXEL_FLOATS)
      row += drawn.size / size.width
    }
    return floats?.image(colorSpace = null) ?: codes
  }

  @OptIn(ExperimentalForeignApi::class)
  private fun inPictureLight(transfer: HdrTransfer): CIImage? {
    val bands = reader()?.let { StoredBands(codes, size, it, bandTexels) } ?: return null
    val space = transfer.createSignalSpace() ?: return null
    try {
      val floats = heldFloats()
      try {
        bands.forEach { row, samples ->
          val texels = pictureLight(color, samples)
          texels.signalInPlace(transfer)
          floats.write(row, texels)
        }
      } catch (thrown: Throwable) {
        floats.release()
        throw thrown
      }
      return floats.image(space)
    } finally {
      CGColorSpaceRelease(space)
    }
  }
}

private fun FloatArray.signalInPlace(transfer: HdrTransfer) {
  val nits = FloatArray(ALPHA)
  var signal = FloatArray(ALPHA)
  for (offset in indices step TEXEL_FLOATS) {
    val changed = this[offset] != nits[0] || this[offset + 1] != nits[1] || this[offset + 2] != nits[2]
    if (offset == 0 || changed) {
      copyInto(nits, 0, offset, offset + ALPHA)
      signal = transfer.signalFromNits(nits)
    }
    val alpha = this[offset + ALPHA]
    repeat(ALPHA) { this[offset + it] = signal[it] * alpha }
  }
}

private fun ShortArray.isEightBit(): Boolean = all { (it.toInt() and SAMPLE_MASK) % EIGHT_BIT_STEP == 0 }

private fun IntArray.premultipliedInto(floats: FloatArray) {
  forEachIndexed { index, color ->
    val offset = index * TEXEL_FLOATS
    val alpha = (color ushr ALPHA_SHIFT).toFloat() / TOP_CODE
    floats[offset] = ((color shr RED_SHIFT) and CODE_MASK).toFloat() / TOP_CODE * alpha
    floats[offset + 1] = ((color shr GREEN_SHIFT) and CODE_MASK).toFloat() / TOP_CODE * alpha
    floats[offset + 2] = (color and CODE_MASK).toFloat() / TOP_CODE * alpha
    floats[offset + ALPHA] = alpha
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun HdrTransfer.createSignalSpace(): CGColorSpaceRef? =
  CGColorSpaceCreateWithName(
    when (this) {
      HdrTransfer.Pq -> kCGColorSpaceITUR_2100_PQ
      HdrTransfer.Hlg -> kCGColorSpaceITUR_2100_HLG
    },
  )

private const val TEXEL_FLOATS = 4
private const val ALPHA = 3
private const val CODE_MASK = 0xFF
private const val ALPHA_SHIFT = 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.taggedWithCodesOf(colorSpace: ColorSpace): CIImage {
  val space = colorSpace.createCodeSpace()

  try {
    return imageByColorMatchingColorSpaceToWorkingSpace(space) ?: this
  } finally {
    CGColorSpaceRelease(space)
  }
}
