package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.CoreImageEffect
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FrameInfo
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.withColorMatrix
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.CropRect
import dev.jordond.filmstrip.effects.geometry.Flip
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.geometry.regionAt
import dev.jordond.filmstrip.effects.geometry.retainedRect
import dev.jordond.filmstrip.effects.overlay.AnimatedFlipbookRead
import dev.jordond.filmstrip.effects.overlay.Flipbook
import dev.jordond.filmstrip.effects.overlay.FlipbookRead
import dev.jordond.filmstrip.effects.overlay.HeldBytes
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.LoweringPictures
import dev.jordond.filmstrip.effects.overlay.OverlayPixels
import dev.jordond.filmstrip.effects.overlay.PictureRead
import dev.jordond.filmstrip.effects.overlay.SharedAnimations
import dev.jordond.filmstrip.effects.overlay.SheetPixels
import dev.jordond.filmstrip.effects.overlay.SpriteSheet
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.animatedBy
import dev.jordond.filmstrip.effects.overlay.compositedOnto
import dev.jordond.filmstrip.effects.overlay.cutInto
import dev.jordond.filmstrip.effects.overlay.decodedPicture
import dev.jordond.filmstrip.effects.overlay.drawnRangeWithin
import dev.jordond.filmstrip.effects.overlay.drawnTextSize
import dev.jordond.filmstrip.effects.overlay.encodedRead
import dev.jordond.filmstrip.effects.overlay.flipbookOver
import dev.jordond.filmstrip.effects.overlay.flipbookRefusal
import dev.jordond.filmstrip.effects.overlay.frameWithin
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rasterizeText
import dev.jordond.filmstrip.effects.overlay.resolvedFrom
import dev.jordond.filmstrip.effects.overlay.sharedAnimation
import dev.jordond.filmstrip.effects.spatial.GaussianBlur
import dev.jordond.filmstrip.effects.spatial.Vignette
import dev.jordond.filmstrip.effects.spatial.toStep
import dev.jordond.filmstrip.geometry.FlipAxis
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.picture.PictureCrop
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGAffineTransformMakeRotation
import platform.CoreGraphics.CGAffineTransformMakeScale
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIImage
import kotlin.math.PI

/**
 * Lowers the built-in catalogue onto Core Image.
 */
@OptIn(ExperimentalForeignApi::class)
public actual class BuiltInEffectResolver actual constructor() : EffectResolver {
  private val pictures = LoweringPictures<HeldBytes> { it.encodedRead() }
  private val animations = SharedAnimations()

  /**
   * Reads every overlay picture [composition] names by path or URI, so one named twice is one read for this lowering,
   * and holds the frames of every animated picture it names, so one named twice is composited and held once.
   */
  override suspend fun prepare(composition: Composition) {
    pictures.readFor(composition)
    animations.readFor(composition)
  }

  actual override fun resolve(
    spec: EffectSpec,
    capabilities: RenderCapabilities,
    attributes: Attributes,
  ): EffectResolution? {
    if (capabilities.api != RenderApi.CoreImage && capabilities.api != RenderApi.Metal) {
      return null
    }

    return when (spec) {
      is Rotate -> step { image, _ -> image.rotated(spec.degrees.toDouble()) }
      is Flip -> step { image, _ -> image.flipped(spec.axis) }
      is Crop -> step { image, frame -> image.cropped(spec.retainedRect(frame.attributes.inputSize)) }
      is CropRect -> step { image, _ -> image.cropped(spec.rect) }
      is KenBurns -> spec.toStep()
      is Scale -> step { image, _ -> image.scaledToHeight(spec.heightPx) }
      is GaussianBlur -> spec.toStep()
      is Vignette -> spec.toStep()
      is ImageOverlay -> spec.toOverlay(attributes)
      is TextOverlay -> spec.toOverlay(capabilities, attributes)
      else -> spec.toColorStep()
    }
  }

  private fun EffectSpec.toColorStep(): EffectResolution? {
    val matrix = colorMatrixOf(this) ?: return null

    return step { image, frame ->
      image.withColorMatrix(matrix, frame.attributes.hdrTransfer, frame.attributes.colorSpace)
    }
  }

  private fun KenBurns.toStep(): EffectResolution =
    step { image, frame -> image.panned(regionAt(frame.compositionTime, frame.attributes.span)) }

  private fun ImageOverlay.toOverlay(attributes: Attributes): EffectResolution {
    val held = pictures[image]
    held.refusal?.let { return EffectResolution.Unsupported(id, it) }
    sheet?.let { flipbookRefusal(attributes) }?.let { return EffectResolution.Unsupported(id, it) }
    held.bytes?.let { toAnimatedOverlay(it, attributes) }?.let { return it }
    val raster =
      when (val read = decodedPicture(held.bytes, asBitmap = sheet != null)) {
        is PictureRead.Read -> read.value
        is PictureRead.Unreadable -> return EffectResolution.Unsupported(id, unreadableImage(image))
        is PictureRead.Refused -> return EffectResolution.Unsupported(id, unreadSamples(read.reason))
        is PictureRead.Unsupported -> return EffectResolution.Unsupported(id, read.message)
      }
    if (sheet != null) return toSheetOverlay(sheet, raster, attributes)
    val size = raster.size
    val drawnRange = drawnRangeWithin(attributes.span)

    return resolution(raster.limits) { image, frame ->
      val sampled = frameWithin(drawnRange, frame.compositionTime)
      if (sampled == null) {
        image
      } else {
        val input = frame.attributes.inputSize
        val placement = placedOn(input, size).animatedBy(sampled)
        raster.enteringFrame(frame.attributes.hdrTransfer, frame.attributes.colorSpace).compositedOnto(
          image,
          placement,
          input,
          sampled.opacity,
          frame.attributes.hdrTransfer,
          frame.attributes.colorSpace,
        )
      }
    }
  }

  private fun ImageOverlay.toSheetOverlay(
    sheet: SpriteSheet,
    raster: OverlayPixels,
    attributes: Attributes,
  ): EffectResolution {
    val read = sheet.flipbookOver(raster.size)
    val flipbook = (read as? FlipbookRead.Drawn)?.flipbook
    val crops =
      when (read) {
        is FlipbookRead.Refused -> return EffectResolution.Unsupported(id, read.message)
        is FlipbookRead.Still -> listOf(read.cell)
        is FlipbookRead.Drawn -> read.flipbook.cells
      }
    val atColor = raster.color != null || attributes.hdrTransfer != null
    val cells =
      when (val cut = raster.cutInto(crops, atColor)) {
        is PictureRead.Read -> cut.value
        is PictureRead.Unsupported -> return EffectResolution.Unsupported(id, cut.message)
        is PictureRead.Refused -> return EffectResolution.Unsupported(id, cut.reason)
        PictureRead.Unreadable -> return EffectResolution.Unsupported(id, unreadableImage(image))
      }

    return flipbookStep(cells, flipbook, crops, attributes, raster.limits)
  }

  private fun ImageOverlay.toAnimatedOverlay(
    bytes: ByteArray,
    attributes: Attributes,
  ): EffectResolution? {
    val shared = sharedAnimation(animations, bytes, attributes)
    val read =
      when (val read = shared.read) {
        AnimatedFlipbookRead.Still -> return null
        is AnimatedFlipbookRead.Refused -> return EffectResolution.Unsupported(id, read.message)
        is AnimatedFlipbookRead.Drawn -> read
      }
    val cells =
      when (val framed = checkNotNull(shared.cells)) {
        is PictureRead.Read -> framed.value
        is PictureRead.Unsupported -> return EffectResolution.Unsupported(id, framed.message)
        is PictureRead.Refused -> return EffectResolution.Unsupported(id, unreadSamples(framed.reason))
        PictureRead.Unreadable -> return EffectResolution.Unsupported(id, unreadableImage(image))
      }

    return flipbookStep(cells, read.flipbook, read.flipbook.cells, attributes, emptyList())
  }

  private fun ImageOverlay.flipbookStep(
    cells: SheetPixels,
    flipbook: Flipbook?,
    crops: List<PictureCrop>,
    attributes: Attributes,
    limits: List<Degradation>,
  ): EffectResolution {
    val drawnRange = drawnRangeWithin(attributes.span)
    val rate = checkNotNull(attributes.frameRate)

    return resolution(limits) { image, frame ->
      val sampled = frameWithin(drawnRange, frame.compositionTime)
      if (sampled == null) {
        image
      } else {
        val input = frame.attributes.inputSize
        val shown = flipbook?.cellAt(drawnRange.start, frame.compositionTime, rate) ?: crops.first()
        cells.enteringFrame(shown, frame.attributes.hdrTransfer, frame.attributes.colorSpace).compositedOnto(
          image,
          placedOn(input, cells.cell).animatedBy(sampled),
          input,
          sampled.opacity,
          frame.attributes.hdrTransfer,
          frame.attributes.colorSpace,
        )
      }
    }
  }

  private fun TextOverlay.toOverlay(
    capabilities: RenderCapabilities,
    attributes: Attributes,
  ): EffectResolution =
    resolvedFrom(capabilities, { rasterizeText(text, style, attributes.layoutSize) }) { raster ->
      val size = raster.size
      val drawnRange = drawnRangeWithin(attributes.span)

      step { image, frame ->
        val sampled = frameWithin(drawnRange, frame.compositionTime)
        if (sampled == null) {
          image
        } else {
          val drawn = frame.attributes.drawnTextSize(size)
          raster.enteringFrame(frame.attributes.hdrTransfer, frame.attributes.colorSpace).compositedOnto(
            image,
            placedOn(drawn).animatedBy(sampled),
            frame.attributes.inputSize,
            sampled.opacity,
            frame.attributes.hdrTransfer,
            frame.attributes.colorSpace,
          )
        }
      }
    }

  private fun step(block: (CIImage, FrameInfo) -> CIImage): EffectResolution = resolution(emptyList(), block)

  private fun resolution(
    limits: List<Degradation>,
    block: (CIImage, FrameInfo) -> CIImage,
  ): EffectResolution {
    val effect = PlatformEffect(CoreImageEffect(block))
    return if (limits.isEmpty()) EffectResolution.Resolved(effect) else EffectResolution.Degraded(effect, limits)
  }

  private fun CIImage.rotated(degrees: Double): CIImage {
    val transform = CGAffineTransformMakeRotation(degrees * PI / STRAIGHT_ANGLE)
    val turned = imageByApplyingTransform(transform)
    if (degrees.rem(QUARTER_ANGLE) == 0.0) return turned.atOrigin()
    val box = turned.extent
    val black = CIImage.blackImage().imageByCroppingToRect(box)
    val shape = CIImage.whiteImage().imageByCroppingToRect(extent).imageByApplyingTransform(transform)
    val mask = shape.imageByCompositingOverImage(black)
    return turned
      .imageByApplyingFilter("CIBlendWithMask", mapOf("inputBackgroundImage" to black, "inputMaskImage" to mask))
      .imageByCroppingToRect(box)
      .atOrigin()
  }

  private fun CIImage.flipped(axis: FlipAxis): CIImage =
    imageByApplyingTransform(
      when (axis) {
        FlipAxis.Horizontal -> CGAffineTransformMakeScale(-1.0, 1.0)
        FlipAxis.Vertical -> CGAffineTransformMakeScale(1.0, -1.0)
      },
    ).atOrigin()

  private fun CIImage.cropped(rect: NormalizedRect): CIImage =
    extent
      .useContents {
        this@cropped.imageByCroppingToRect(
          CGRectMake(
            x = origin.x + size.width * rect.left,
            y = origin.y + size.height * (1f - rect.bottom),
            width = size.width * rect.width,
            height = size.height * rect.height,
          ),
        )
      }.atOrigin()

  private fun CIImage.panned(rect: NormalizedRect): CIImage =
    cropped(rect)
      .imageByApplyingTransform(CGAffineTransformMakeScale(1.0 / rect.width, 1.0 / rect.height))
      .atOrigin()

  private fun CIImage.scaledToHeight(targetHeight: Int): CIImage =
    extent
      .useContents {
        if (size.height <= 0.0) {
          this@scaledToHeight
        } else {
          val factor = targetHeight / size.height
          this@scaledToHeight.imageByApplyingTransform(CGAffineTransformMakeScale(factor, factor))
        }
      }.atOrigin()
}

private const val STRAIGHT_ANGLE = 180.0
private const val QUARTER_ANGLE = 90.0

internal fun unreadableImage(image: ImageSource): String =
  "The overlay image ${image.describe()} could not be decoded. Check that the path or URL is readable by this " +
    "process, and that the bytes hold a picture ImageIO or Core Image decodes on this OS, like PNG, JPEG, HEIC, " +
    "AVIF, WebP or JPEG XL."

internal fun unreadSamples(reason: String): String =
  "The overlay image could not be read. ImageIO decoded the picture, and this backend draws the samples it decodes " +
    "to, which it could not read. $reason"
