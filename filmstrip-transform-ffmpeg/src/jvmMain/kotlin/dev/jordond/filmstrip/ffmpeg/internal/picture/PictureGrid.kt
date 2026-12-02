package dev.jordond.filmstrip.ffmpeg.internal.picture

import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.color.YcbcrReading
import dev.jordond.filmstrip.color.pictureCodesFor
import dev.jordond.filmstrip.color.ycbcrCodes
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.heif.HeifCanvasFill
import dev.jordond.filmstrip.picture.heif.HeifGrid
import dev.jordond.filmstrip.picture.heif.HeifGridRead
import dev.jordond.filmstrip.picture.heif.HeifOverlay
import dev.jordond.filmstrip.picture.heif.HeifOverlayRead
import dev.jordond.filmstrip.picture.heif.heifPrimaryGrid
import dev.jordond.filmstrip.picture.heif.heifPrimaryOverlay
import dev.jordond.filmstrip.picture.heifPrimaryIsTiled
import kotlin.math.roundToInt

internal sealed interface PrimaryLayout {
  object Single : PrimaryLayout

  sealed interface Assembled : PrimaryLayout {
    val size: Size
  }

  class Grid(
    val grid: HeifGrid,
  ) : Assembled {
    override val size: Size
      get() = grid.size
  }

  class Overlay(
    val overlay: HeifOverlay,
  ) : Assembled {
    override val size: Size
      get() = overlay.size
  }

  class Refused(
    val reason: String,
  ) : PrimaryLayout
}

internal fun primaryLayout(bytes: ByteArray?): PrimaryLayout {
  if (bytes == null) return PrimaryLayout.Single
  heifPrimaryGrid(bytes)?.let { read ->
    return when (read) {
      is HeifGridRead.Read -> PrimaryLayout.Grid(read.grid)
      is HeifGridRead.Refused -> PrimaryLayout.Refused(read.reason)
    }
  }
  heifPrimaryOverlay(bytes)?.let { read ->
    return when (read) {
      is HeifOverlayRead.Read -> PrimaryLayout.Overlay(read.overlay)
      is HeifOverlayRead.Refused -> PrimaryLayout.Refused(read.reason)
    }
  }
  return if (heifPrimaryIsTiled(bytes)) PrimaryLayout.Refused(UNASSEMBLED_REASON) else PrimaryLayout.Single
}

internal fun gridAssembly(
  grid: HeifGrid,
  filter: String,
  planes: PictureRoute.Planes? = null,
): Assembly {
  val merged = planes?.reading == YcbcrReading.Identity
  val tile = if (merged) filter else PASS_THROUGH
  val post = if (merged) PASS_THROUGH else filter
  return Assembly(grid.size, AssemblyLayout.Tiles(grid), tile, FrameKind.Y4m, null, { null }, null, post)
}

internal fun overlayAssembly(
  overlay: HeifOverlay,
  filter: String,
  color: PictureColor?,
  deep: Boolean,
): Assembly {
  val opaque = overlay.fill.opaque || !overlay.fillShown
  val pin =
    when {
      deep -> if (opaque) "rgb48be" else "rgba64be"
      else -> if (opaque) "rgb24" else "rgba"
    }
  val read = "$filter,format=$pin"
  val layout = AssemblyLayout.Cuts(overlay.shown, overlay.inputs.first().item)
  val texels = { format: String -> canvasTexels(overlay.fill, color, format) }
  return Assembly(overlay.size, layout, read, FrameKind.Pam, null, texels, "$read,$PASS_THROUGH", PASS_THROUGH)
}

internal fun planesAssembly(
  overlay: HeifOverlay,
  filter: String,
  canvas: PlanesCanvas,
  post: String = "",
): Assembly {
  val tag = "setparams=range=${if (canvas.fullRange) "pc" else "tv"}:colorspace=bt709"
  val texels = { format: String -> canvasPlanes(format)?.let { canvas.texels(it) } }
  return Assembly(
    overlay.size,
    AssemblyLayout.Cuts(overlay.shown, unshown = null),
    "$filter,$tag",
    FrameKind.Y4m,
    canvas.format,
    texels,
    null,
    "$tag,setsar=1$post",
  )
}

internal fun canvasTexels(
  fill: HeifCanvasFill,
  color: PictureColor?,
  format: String,
): List<ByteArray>? {
  val (red, green, blue) = pictureCodesFor(fill.red, fill.green, fill.blue, color)
  val codes = listOf(red, green, blue, fill.alpha)
  val narrow = { channels: Int -> codes.take(channels).map { (it * BYTE_MAX / WIDE_MAX).roundToInt().toByte() } }
  val wide = { channels: Int -> codes.take(channels).flatMap { listOf((it shr BYTE_BITS).toByte(), it.toByte()) } }
  val texel =
    when (format) {
      "rgb24" -> narrow(RGB)
      "rgba" -> narrow(RGBA)
      "rgb48be" -> wide(RGB)
      "rgba64be" -> wide(RGBA)
      else -> return null
    }
  return listOf(texel.toByteArray())
}

internal class PlanesCanvas(
  val format: String,
  val codes: IntArray,
  val fullRange: Boolean,
) {
  fun texels(planes: List<Plane>): List<ByteArray> =
    planes.mapIndexed { index, plane ->
      val code = codes[index]
      if (plane.texelBytes ==
        1
      ) {
        byteArrayOf(code.toByte())
      } else {
        byteArrayOf(code.toByte(), (code shr BYTE_BITS).toByte())
      }
    }

  companion object {
    fun of(
      fill: HeifCanvasFill,
      color: PictureColor?,
      route: PictureRoute.Planes,
    ): PlanesCanvas {
      val (red, green, blue) = pictureCodesFor(fill.red, fill.green, fill.blue, color)
      val codes = route.reading.ycbcrCodes(red, green, blue, route.bitDepth, route.fullRange)
      return PlanesCanvas(planarYuv(route.bitDepth), codes, route.fullRange)
    }
  }
}

internal const val UNASSEMBLED_REASON =
  "The overlay image's primary item is derived from other images in a way filmstrip does not put together on ffmpeg, " +
    "so this overlay picture cannot be drawn."

private const val RGB = 3
private const val RGBA = 4
private const val BYTE_BITS = 8
private const val BYTE_MAX = 255.0
private const val WIDE_MAX = 65535
