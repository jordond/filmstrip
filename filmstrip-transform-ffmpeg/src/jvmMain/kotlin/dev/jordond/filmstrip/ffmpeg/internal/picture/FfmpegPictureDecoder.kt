package dev.jordond.filmstrip.ffmpeg.internal.picture

import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.overlay.DecodedPicture
import dev.jordond.filmstrip.effects.overlay.OverlayPictureDecode
import dev.jordond.filmstrip.effects.overlay.OverlayPictureDecoder
import dev.jordond.filmstrip.effects.overlay.OverlayPictureRead
import dev.jordond.filmstrip.effects.overlay.decodedPng
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.probeDeadline
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.filePathOf
import dev.jordond.filmstrip.picture.heif.HeifAlpha
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
import dev.jordond.filmstrip.picture.heif.heifAlpha
import dev.jordond.filmstrip.picture.heif.heifCodedSizeRefusal
import dev.jordond.filmstrip.picture.heif.heifWithExplicitCodestreamColor
import dev.jordond.filmstrip.picture.heif.heifWithoutOrientation
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

internal actual fun decodingOverlayPictures(
  resolvers: List<EffectResolver>,
  toolchain: Toolchain,
): List<EffectResolver> {
  val decoder = FfmpegPictureDecoder(toolchain.ffmpeg)
  return resolvers.map { if (it is BuiltInEffectResolver) BuiltInEffectResolver(decoder) else it }
}

internal class FfmpegPictureDecoder(
  private val ffmpeg: String,
  private val timeoutMillis: Long = probeDeadline().inWholeMilliseconds,
  private val scratch: File? = null,
  private val write: (File, ByteArray) -> Unit = File::writeBytes,
) : OverlayPictureDecoder {
  override fun decode(image: ImageSource): OverlayPictureDecode<DecodedPicture> {
    val deadline = deadlineFromNow()
    val bytes = encodedBytes(image)
    val still = bytes?.let(::webpStillOf)
    if (bytes != null && still is WebpStill.Lossy) {
      return decodedWebpStills(ffmpeg, listOf(bytes to still), deadline, timeoutMillis, scratch, write).single()
    }
    bytes?.let(::heifCodedSizeRefusal)?.let { return OverlayPictureRead.Refused(it) }
    val alpha = bytes?.let(::heifAlpha)
    alpha?.refusal?.let { return OverlayPictureRead.Refused(it) }
    val route = pictureRoute(bytes?.let(::pictureYcbcrCoding))
    return when (route) {
      is PictureRoute.Refused -> {
        OverlayPictureDecode.Undrawn(route.reason)
      }
      is PictureRoute.Converted -> {
        val alone = "${route.filter},$PNG_SAMPLES"
        val read = FrameRead(route.filter, PNG_ON_STDOUT, null, ::decodedPng, { it }, DecodedPicture::size, alone)
        decodedThrough(image, bytes, alpha, deadline, read) { picture, plane -> plane?.appliedTo(picture) ?: picture }
      }
      is PictureRoute.Planes -> {
        val planes: (InputStream) -> YuvPlanes? = { yuv4mpegPlanes(it, route.bitDepth) }
        val read = FrameRead(route.filter, PLANES_ON_STDOUT, route, planes, { it }, YuvPlanes::size)
        decodedThrough(image, bytes, alpha, deadline, read) { planes, plane ->
          decodedPlanes(planes, route.evaluator, plane)
        }
      }
    }
  }

  override fun decodeAll(images: List<ImageSource>): List<OverlayPictureDecode<DecodedPicture>> {
    val deadline = deadlineFromNow()
    val stills =
      images.map { image ->
        val bytes = encodedBytes(image)
        bytes?.let(::webpStillOf)?.let { bytes to it }
      }
    val decoded =
      decodedWebpStills(ffmpeg, stills.filterNotNull(), deadline, timeoutMillis, scratch, write).iterator()
    return images.mapIndexed { index, image -> if (stills[index] == null) decode(image) else decoded.next() }
  }

  private fun <R : Any, C> decodedThrough(
    image: ImageSource,
    bytes: ByteArray?,
    alpha: HeifAlpha?,
    deadline: Long,
    read: FrameRead<R, C>,
    draw: (C, PictureAlpha?) -> DecodedPicture,
  ): OverlayPictureDecode<DecodedPicture> {
    val handed =
      bytes?.let {
        when (val heif = heifWithExplicitCodestreamColor(it)) {
          is UnturnedHeif.Refused -> return OverlayPictureDecode.Undrawn(heif.message)
          is UnturnedHeif.Handed -> heif.bytes
        }
      }
    val color =
      when (val layout = primaryLayout(bytes)) {
        is PrimaryLayout.Refused -> {
          return OverlayPictureRead.Refused(layout.reason)
        }
        is PrimaryLayout.Single -> {
          readThrough(image, bytes, handed) { input ->
            val command = opening(input) + listOf("-frames:v", "1", "-vf", read.alone) + read.output
            ranToEnd(command, deadline, timeoutMillis, null, read.collect, read.parse)
          }
        }
        is PrimaryLayout.Assembled -> {
          val assembly = assemblyOf(layout, read.filter, read.planes, checkNotNull(bytes))
          val held = checkNotNull(handed)
          assembled(ffmpeg, assembly, held, deadline, timeoutMillis, scratch, read.output, read.collect, read.parse)
        }
      }
    return when (color) {
      is OverlayPictureRead.Refused -> color
      is OverlayPictureRead.Expired -> color
      is OverlayPictureRead.Read -> withAlpha(handed, alpha, deadline, color.value, read.sizeOf(color.value), draw)
    }
  }

  private class FrameRead<R : Any, C>(
    val filter: String,
    val output: List<String>,
    val planes: PictureRoute.Planes?,
    val collect: (InputStream) -> R?,
    val parse: (R) -> C?,
    val sizeOf: (C) -> Size,
    val alone: String = filter,
  )

  @Throws(InterruptedException::class)
  private fun <C> withAlpha(
    bytes: ByteArray?,
    alpha: HeifAlpha?,
    deadline: Long,
    color: C,
    size: Size,
    draw: (C, PictureAlpha?) -> DecodedPicture,
  ): OverlayPictureRead<DecodedPicture> {
    if (alpha == null) return OverlayPictureRead.Read(draw(color, null))
    val held = checkNotNull(bytes)
    val plane =
      when (val assembly = alphaAssembly(alpha)) {
        null -> {
          decodedAlone(
            ffmpeg,
            alpha.item,
            held,
            ALPHA_FORMAT,
            deadline,
            timeoutMillis,
            PNG_ON_STDOUT,
            ::decodedPng,
            { it },
          )
        }
        else -> {
          assembled(
            ffmpeg,
            assembly,
            held,
            deadline,
            timeoutMillis,
            scratch,
            PNG_ON_STDOUT,
            ::decodedPng,
            { it },
          )
        }
      }
    return when (plane) {
      is OverlayPictureRead.Refused -> {
        plane
      }
      is OverlayPictureRead.Expired -> {
        plane
      }
      is OverlayPictureRead.Read -> {
        val read = pictureAlpha(plane.value, alpha)
        if (read.size != size) return OverlayPictureRead.Refused(alphaSizeReason(read.size, size))
        OverlayPictureRead.Read(draw(color, read))
      }
    }
  }

  override fun measure(image: ImageSource): OverlayPictureRead<Size> {
    val bytes = encodedBytes(image)
    bytes?.let(::heifCodedSizeRefusal)?.let { return OverlayPictureRead.Refused(it) }
    val handed =
      bytes?.let {
        when (val heif = heifWithoutOrientation(it)) {
          is UnturnedHeif.Refused -> return OverlayPictureRead.Refused(heif.message)
          is UnturnedHeif.Handed -> heif.bytes
        }
      }
    return when (val layout = primaryLayout(bytes)) {
      is PrimaryLayout.Refused -> {
        OverlayPictureRead.Refused(layout.reason)
      }
      is PrimaryLayout.Assembled -> {
        OverlayPictureRead.Read(layout.size)
      }
      is PrimaryLayout.Single -> {
        readThrough(image, bytes, handed) { input ->
          val command = opening(input) + listOf("-frames:v", "1", "-vf", PASS_THROUGH) + SIZE_ON_STDOUT
          ranToEnd(command, deadlineFromNow(), timeoutMillis, null, ::wholeStream, ::sizeOfFrameCrc)
        }
      }
    }
  }

  private fun opening(input: String): List<String> =
    listOf(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-noautorotate", "-threads", "1", "-i", input)

  private fun <T> readThrough(
    image: ImageSource,
    bytes: ByteArray?,
    handed: ByteArray?,
    read: (String) -> OverlayPictureRead<T>,
  ): OverlayPictureRead<T> {
    val named = pathOf(image)
    val scratch = handed?.takeIf { named == null || it !== bytes }
    val written =
      scratch?.let {
        when (val file = writtenToFile(it)) {
          is OverlayPictureRead.Read -> file.value
          is OverlayPictureRead.Refused -> return file
          is OverlayPictureRead.Expired -> return file
        }
      }
    val input = written?.absolutePath ?: checkNotNull(named)

    return try {
      read(input)
    } finally {
      written?.delete()
    }
  }

  private fun writtenToFile(bytes: ByteArray): OverlayPictureRead<File> {
    val file =
      try {
        File.createTempFile(SCRATCH_PREFIX, ".png", scratch)
      } catch (unwritable: IOException) {
        return OverlayPictureRead.Refused(unwritable.message.orEmpty())
      }

    var whole = false
    try {
      write(file, bytes)
      whole = true
    } catch (unwritable: IOException) {
      return OverlayPictureRead.Refused(unwritable.message.orEmpty())
    } finally {
      if (!whole) file.delete()
    }
    return OverlayPictureRead.Read(file)
  }

  private fun deadlineFromNow(): Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
}

private fun assemblyOf(
  layout: PrimaryLayout.Assembled,
  filter: String,
  planes: PictureRoute.Planes?,
  bytes: ByteArray,
): Assembly =
  when (layout) {
    is PrimaryLayout.Grid -> {
      gridAssembly(layout.grid, filter, planes)
    }
    is PrimaryLayout.Overlay -> {
      val color = pictureColor(bytes)
      val overlay = layout.overlay
      planes?.let { planesAssembly(overlay, filter, PlanesCanvas.of(overlay.fill, color, it)) }
        ?: overlayAssembly(overlay, filter, color, deep = pictureYcbcrCoding(bytes)?.bitDepth != EIGHT_BITS)
    }
  }

private fun pathOf(image: ImageSource): String? =
  when (val arm = image) {
    is ImageSource.Path -> arm.path
    is ImageSource.Uri -> filePathOf(arm.uri) ?: arm.uri
    is ImageSource.Bytes -> null
  }

private fun encodedBytes(image: ImageSource): ByteArray? =
  if (image is ImageSource.Bytes) image.unsafeBytes() else pathOf(image)?.let { readable(File(it)) }

private fun wholeStream(stream: InputStream): ByteArray? = stream.readAllBytes().takeIf { it.isNotEmpty() }

private fun readable(file: File): ByteArray? =
  try {
    file.takeIf { it.isFile }?.readBytes()
  } catch (unreadable: IOException) {
    null
  } catch (forbidden: SecurityException) {
    null
  } catch (tooLarge: OutOfMemoryError) {
    null
  }

internal fun sizeOfFrameCrc(output: ByteArray): Size? {
  val dimensions =
    output
      .decodeToString()
      .lineSequence()
      .firstOrNull { it.startsWith(FRAMECRC_DIMENSIONS) }
      ?.removePrefix(FRAMECRC_DIMENSIONS)
      ?.trim() ?: return null
  val width = dimensions.substringBefore('x').toIntOrNull()
  val height = dimensions.substringAfter('x', "").toIntOrNull()
  return if (width != null && height != null && width > 0 && height > 0) Size(width, height) else null
}

private val PNG_ON_STDOUT = listOf("-c:v", "png", "-f", "image2pipe", "-")

private const val PNG_SAMPLES = "format=rgb24|rgba|rgb48be|rgba64be|gray|gray16be|ya8|ya16be"

private val PLANES_ON_STDOUT = listOf("-f", "yuv4mpegpipe", "-strict", "-1", "-")

private val SIZE_ON_STDOUT = listOf("-c:v", "wrapped_avframe", "-f", "framecrc", "-")

private const val FRAMECRC_DIMENSIONS = "#dimensions 0:"

private const val SCRATCH_PREFIX = "filmstrip-overlay"
