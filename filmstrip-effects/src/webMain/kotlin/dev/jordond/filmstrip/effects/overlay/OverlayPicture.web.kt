@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageBitmap
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.orientedSamples
import kotlin.js.ExperimentalWasmJsInterop

internal class OverlayPicture(
  val source: OverlaySource,
  val size: Size,
  val color: PictureColor?,
  val limits: List<Degradation> = emptyList(),
  val orientation: PictureOrientation = PictureOrientation.Normal,
) {
  val shownSize: Size get() = orientation.orientedSize(size)
}

internal fun PictureOrientation.laidOut(
  stored: Size,
  rgba: ShortArray,
): Pair<Size, ShortArray> =
  if (this == PictureOrientation.Normal) stored to rgba else orientedSize(stored) to orientedSamples(this, rgba, stored)

internal fun ImageBitmap.clapCut(crop: PictureCrop?): PictureCrop? =
  crop?.takeUnless { it.keepsAll(Size(width, height)) }

internal fun bitmapOptions(fit: Size? = null): JsAny {
  if (fit == null) return JSON.parse(BITMAP_OPTIONS)
  val resize = ""","resizeWidth":${fit.width},"resizeHeight":${fit.height},"resizeQuality":"high"}"""
  return JSON.parse(BITMAP_OPTIONS.dropLast(1) + resize)
}

private const val BITMAP_OPTIONS =
  """{"colorSpaceConversion":"none","imageOrientation":"none","premultiplyAlpha":"none"}"""
