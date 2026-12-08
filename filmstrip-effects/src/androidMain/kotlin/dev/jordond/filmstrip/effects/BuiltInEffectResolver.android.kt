package dev.jordond.filmstrip.effects

import androidx.media3.common.Effect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.ScaleAndRotateTransformation
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.color.brightnessDisplayGain
import dev.jordond.filmstrip.color.brightnessSceneGain
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effects.color.ColorMatrixEffect
import dev.jordond.filmstrip.effects.color.HdrColorMatrixEffect
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.uniformScale
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.CropRect
import dev.jordond.filmstrip.effects.geometry.Flip
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.KenBurnsTransformation
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.geometry.TurnedFrameEffect
import dev.jordond.filmstrip.effects.geometry.retainedRect
import dev.jordond.filmstrip.effects.overlay.AnimatedCellsRead
import dev.jordond.filmstrip.effects.overlay.AnimatedFlipbookRead
import dev.jordond.filmstrip.effects.overlay.CellBitmaps
import dev.jordond.filmstrip.effects.overlay.ContextlessPicture
import dev.jordond.filmstrip.effects.overlay.DecodedPicture
import dev.jordond.filmstrip.effects.overlay.DecoderLimit
import dev.jordond.filmstrip.effects.overlay.EncodedPicture
import dev.jordond.filmstrip.effects.overlay.FlipbookRead
import dev.jordond.filmstrip.effects.overlay.HalfFloatCurve
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.LoweringPictures
import dev.jordond.filmstrip.effects.overlay.OPEN_GL_ES
import dev.jordond.filmstrip.effects.overlay.OverlayEffect
import dev.jordond.filmstrip.effects.overlay.OverlayPlacement
import dev.jordond.filmstrip.effects.overlay.PictureRead
import dev.jordond.filmstrip.effects.overlay.Raster
import dev.jordond.filmstrip.effects.overlay.RasterOverlay
import dev.jordond.filmstrip.effects.overlay.RefusedPicture
import dev.jordond.filmstrip.effects.overlay.SharedAnimations
import dev.jordond.filmstrip.effects.overlay.SpriteSheet
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.TextRaster
import dev.jordond.filmstrip.effects.overlay.UnreadablePicture
import dev.jordond.filmstrip.effects.overlay.cutCells
import dev.jordond.filmstrip.effects.overlay.drawnRangeWithin
import dev.jordond.filmstrip.effects.overlay.drawnTextSize
import dev.jordond.filmstrip.effects.overlay.encoded
import dev.jordond.filmstrip.effects.overlay.fitsTextureSide
import dev.jordond.filmstrip.effects.overlay.flipbookOver
import dev.jordond.filmstrip.effects.overlay.flipbookRefusal
import dev.jordond.filmstrip.effects.overlay.halfFloatCurve
import dev.jordond.filmstrip.effects.overlay.media3OverlayResolution
import dev.jordond.filmstrip.effects.overlay.picturePastTextureSide
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rasterFor
import dev.jordond.filmstrip.effects.overlay.rasterizeText
import dev.jordond.filmstrip.effects.overlay.read
import dev.jordond.filmstrip.effects.overlay.resolvedFrom
import dev.jordond.filmstrip.effects.overlay.sharedAnimation
import dev.jordond.filmstrip.effects.overlay.sheetAllocationFailed
import dev.jordond.filmstrip.effects.overlay.sheetCellsRefusal
import dev.jordond.filmstrip.effects.overlay.size
import dev.jordond.filmstrip.effects.spatial.GaussianBlur
import dev.jordond.filmstrip.effects.spatial.SpatialGlEffect
import dev.jordond.filmstrip.effects.spatial.Vignette
import dev.jordond.filmstrip.geometry.FlipAxis
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.picture.PictureCrop
import androidx.media3.effect.Crop as Media3Crop

/**
 * Lowers the built-in catalogue onto Media3's effect classes.
 */
public actual class BuiltInEffectResolver actual constructor() : EffectResolver {
  private val pictures = LoweringPictures<EncodedPicture> { it.encoded(FilmstripContext.get()) }
  private val animations = SharedAnimations()

  /**
   * Reads every overlay picture [composition] names by path or URI, so one named twice is one read for this lowering,
   * and holds the frames of every animated picture it names, so one named twice is held once.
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
    if (capabilities.api != RenderApi.OpenGlEs) return null
    val color = spec.toColorMatrix(attributes.hdrTransfer)
    if (color != null) return color

    return when (spec) {
      is Rotate -> resolved(spec.toMedia3())
      is Flip -> resolved(spec.toMedia3())
      is Crop -> resolved(spec.retainedRect(attributes.inputSize).toMedia3())
      is CropRect -> resolved(spec.rect.toMedia3())
      is KenBurns -> spec.toTransformation(attributes)
      is Scale -> resolved(spec.toMedia3())
      is GaussianBlur -> resolved(SpatialGlEffect(spec, attributes.hdrTransfer))
      is Vignette -> resolved(SpatialGlEffect(spec, attributes.hdrTransfer))
      is ImageOverlay -> spec.toOverlay(capabilities, attributes)
      is TextOverlay -> spec.toOverlay(capabilities, attributes)
      else -> null
    }
  }

  private fun EffectSpec.toColorMatrix(transfer: HdrTransfer?): EffectResolution? {
    val matrix = colorMatrixOf(this) ?: return null
    val scale = matrix.uniformScale

    return resolved(
      when {
        scale != null -> scale.toRgbAdjustment(transfer)
        transfer == null -> ColorMatrixEffect(matrix)
        else -> HdrColorMatrixEffect(matrix, transfer)
      },
    )
  }

  private fun KenBurns.toTransformation(attributes: Attributes): EffectResolution =
    resolved(KenBurnsTransformation(this, attributes.span))

  private fun ImageOverlay.toOverlay(
    capabilities: RenderCapabilities,
    attributes: Attributes,
  ): EffectResolution {
    val encoded = pictures[image]
    if (encoded is EncodedPicture.Read) {
      val shared = sharedAnimation(animations, encoded.bytes, capabilities.maxTextureSize, attributes)
      when (val animated = shared.read) {
        AnimatedFlipbookRead.Still -> Unit
        is AnimatedFlipbookRead.Refused -> return unsupported(id, animated.message)
        is AnimatedFlipbookRead.Drawn -> return toAnimatedOverlay(animated, checkNotNull(shared.cells), attributes)
      }
    }
    return toOverlay(encoded.read(), attributes, capabilities.maxTextureSize)
  }

  private fun ImageOverlay.toAnimatedOverlay(
    drawn: AnimatedFlipbookRead.Drawn,
    cells: AnimatedCellsRead,
    attributes: Attributes,
  ): EffectResolution {
    val canvas = drawn.picture.shown
    val made =
      when (cells) {
        is AnimatedCellsRead.Refused -> return unsupported(id, cells.message)
        is AnimatedCellsRead.Made -> cells
      }
    val drawnRange = drawnRangeWithin(attributes.span)
    val rate = checkNotNull(attributes.frameRate)
    val timed = made.cells.timedAs(drawnRange.start, rate)
    val spec = this
    val placement = placedOn(attributes.inputSize, canvas)
    val effect =
      PlatformEffect {
        RasterOverlay(
          timed.bitmaps.getValue(made.first),
          spec,
          placement,
          canvas,
          drawnRange,
          made.firstLuminance,
          timed,
        )
      }
    return media3OverlayResolution(effect, attributes.hdrTransfer)
  }

  internal fun ImageOverlay.toOverlay(
    picture: PictureRead,
    attributes: Attributes,
    maxSide: Int,
  ): EffectResolution {
    sheet?.let { flipbookRefusal(attributes) }?.let { return unsupported(id, it) }
    val decoded =
      when (picture) {
        UnreadablePicture -> return unsupported(id, unreadableImage(image))
        ContextlessPicture -> return EffectResolution.Failed(
          FilmstripError.ContextMissing(FilmstripContext.MISSING_CONTEXT),
        )
        is RefusedPicture -> return unsupported(id, picture.reason)
        is DecodedPicture -> picture
      }
    if (decoded.bitmap.halfFloatCurve() == HalfFloatCurve.Unknown) return unsupported(id, UNKNOWN_HALF_FLOAT_SPACE)
    val shown = decoded.shownSize
    if (sheet != null) return toSheetOverlay(sheet, decoded, attributes, maxSide)
    if (!fitsTextureSide(shown.width, shown.height, maxSide)) {
      return unsupported(id, picturePastTextureSide(shown.width, shown.height, maxSide, OPEN_GL_ES))
    }
    return resolved(decoded, this, placedOn(attributes.inputSize, shown), attributes)
  }

  private fun ImageOverlay.toSheetOverlay(
    sheet: SpriteSheet,
    decoded: DecodedPicture,
    attributes: Attributes,
    maxSide: Int,
  ): EffectResolution {
    val shown = decoded.shownSize
    val read = sheet.flipbookOver(shown)
    val flipbook = (read as? FlipbookRead.Drawn)?.flipbook
    val crops: List<PictureCrop> =
      when (read) {
        is FlipbookRead.Refused -> return unsupported(id, read.message)
        is FlipbookRead.Still -> listOf(read.cell)
        is FlipbookRead.Drawn -> read.flipbook.cells
      }
    val cell = crops.first().size
    sheetCellsRefusal(shown, cell, crops.size, maxSide)?.let { return unsupported(id, it) }

    val raster =
      try {
        decoded.bitmap.rasterFor(attributes.hdrTransfer, decoded.color, decoded.orientation, decoded.crop)
      } catch (_: OutOfMemoryError) {
        return unsupported(id, sheetAllocationFailed(shown, crops.size))
      }
    val cut =
      try {
        raster.cutCells(crops)
      } catch (_: OutOfMemoryError) {
        return unsupported(id, sheetAllocationFailed(shown, crops.size))
      }
    val drawnRange = drawnRangeWithin(attributes.span)
    val rate = checkNotNull(attributes.frameRate)
    val cells = flipbook?.let { CellBitmaps(cut, cell, it, drawnRange.start, rate) }
    val spec = this
    val placement = placedOn(attributes.inputSize, cell)
    val effect =
      PlatformEffect {
        RasterOverlay(cut.getValue(crops.first()), spec, placement, cell, drawnRange, raster.hdrLuminance, cells)
      }
    return media3OverlayResolution(effect, attributes.hdrTransfer, decoded.limits)
  }

  private fun TextOverlay.toOverlay(
    capabilities: RenderCapabilities,
    attributes: Attributes,
  ): EffectResolution =
    resolvedFrom(
      capabilities,
      { rasterizeText(text, style, attributes.layoutSize, capabilities.maxTextureSize) },
    ) { plated ->
      when (val prepared = plated.rasterFor(attributes.hdrTransfer)) {
        is TextRaster.Refused -> {
          unsupported(id, prepared.reason)
        }
        is TextRaster.Drawn -> {
          resolved(prepared.pixels, plated.size, this, placedOn(attributes.drawnTextSize(plated.size)), attributes)
        }
      }
    }

  private fun resolved(effect: Effect): EffectResolution = EffectResolution.Resolved(PlatformEffect(effect))

  private fun resolved(
    decoded: DecodedPicture,
    spec: OverlayEffect,
    placement: OverlayPlacement,
    attributes: Attributes,
  ): EffectResolution {
    val raster = decoded.bitmap.rasterFor(attributes.hdrTransfer, decoded.color, decoded.orientation, decoded.crop)
    return resolved(raster, raster.bitmap.size(), spec, placement, attributes, decoded.limits)
  }

  @Suppress("LongParameterList")
  private fun resolved(
    raster: Raster,
    size: Size,
    spec: OverlayEffect,
    placement: OverlayPlacement,
    attributes: Attributes,
    limits: List<DecoderLimit> = emptyList(),
  ): EffectResolution {
    val drawnRange = spec.drawnRangeWithin(attributes.span)
    val effect = PlatformEffect { RasterOverlay(raster.bitmap, spec, placement, size, drawnRange, raster.hdrLuminance) }
    return media3OverlayResolution(effect, attributes.hdrTransfer, limits)
  }

  private fun unsupported(
    id: EffectId,
    message: String,
  ): EffectResolution = EffectResolution.Unsupported(id, message)

  private fun Rotate.toMedia3(): Effect =
    if (degrees.mod(QUARTER_TURN_DEGREES) == 0) {
      ScaleAndRotateTransformation.Builder().setRotationDegrees(degrees.toFloat()).build()
    } else {
      TurnedFrameEffect(this)
    }

  private fun Flip.toMedia3(): Effect =
    ScaleAndRotateTransformation
      .Builder()
      .apply {
        when (axis) {
          FlipAxis.Horizontal -> setScale(-1f, 1f)
          FlipAxis.Vertical -> setScale(1f, -1f)
        }
      }.build()

  private fun Float.toRgbAdjustment(transfer: HdrTransfer?): Effect {
    val gain =
      when (transfer) {
        null -> this
        HdrTransfer.Pq -> brightnessDisplayGain(this)
        HdrTransfer.Hlg -> brightnessSceneGain(this)
      }

    return RgbAdjustment
      .Builder()
      .setRedScale(gain)
      .setGreenScale(gain)
      .setBlueScale(gain)
      .build()
  }

  private fun Scale.toMedia3(): Effect = Presentation.createForHeight(heightPx)

  private fun NormalizedRect.toMedia3(): Effect =
    Media3Crop(
      2f * left - 1f,
      2f * right - 1f,
      1f - 2f * bottom,
      1f - 2f * top,
    )
}

private fun unreadableImage(image: ImageSource): String =
  "The overlay image ${image.describe()} could not be read. Check that the path or Uri is readable by this process."

internal const val UNKNOWN_HALF_FLOAT_SPACE =
  "Android decoded the overlay image into a color space other than extended sRGB, so its samples cannot be read " +
    "back as the file stores them."

private const val QUARTER_TURN_DEGREES = 90
