package dev.jordond.filmstrip.ffmpeg.internal.picture

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.overlay.OverlayPictureRead
import dev.jordond.filmstrip.effects.overlay.StillPicture
import dev.jordond.filmstrip.effects.overlay.orientationNodes
import dev.jordond.filmstrip.effects.overlay.stillPicture
import dev.jordond.filmstrip.ffmpeg.internal.lowering.DROP_DISPLAY_MATRIX
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ReadStill
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillAsk
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillReads
import dev.jordond.filmstrip.ffmpeg.internal.lowering.fitScale
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.ffmpeg.internal.process.DEFAULT_BYTES_ROOT
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.probeDeadline
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.filePathOf
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureOrientation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

internal val FFMPEG_ALL_INPUTS_OPEN_LIMIT: String =
  "The still images in this edit are too large to open together. ffmpeg opens every input before it draws the " +
    "first frame and holds each still's decoded picture for the whole export, so this backend reads the stills " +
    "of one export up to ${PICTURE_PEAK_CEILING / BYTES_PER_MEGABYTE} MB of decoded pixels. Give a still a clip " +
    "with no effect so it is read at the size it is drawn at, or use smaller pictures."

internal actual suspend fun stillPicturesOf(
  toolchain: Toolchain,
  asks: List<StillAsk>,
): StillReads {
  if (asks.isEmpty()) return StillReads.Read(emptyMap())

  return withContext(Dispatchers.IO) {
    val decoder = FfmpegPictureDecoder(toolchain.ffmpeg)
    val drawn = mutableMapOf<MediaSource.Image, StillPicture.Drawn>()
    for (source in asks.map { it.source }.distinct()) {
      when (val read = stillPicture(source.image, decoder)) {
        is StillPicture.Drawn -> drawn[source] = read
        is StillPicture.Refused -> return@withContext StillReads.Refused(unreadable(source, read.message))
        is StillPicture.Expired -> return@withContext StillReads.Refused(read.timedOut)
      }
    }
    allInputsOpenRefusal(heldOpenSizes(asks) { drawn.getValue(it).size })?.let {
      return@withContext StillReads.Refused(it)
    }
    val reads = mutableMapOf<StillAsk, ReadStill>()
    for (ask in asks) {
      val picture = drawn.getValue(ask.source)
      val fit = ask.fit
      if (fit == null) {
        reads[ask] = ReadStill(picture.image, picture.size, picture.orientation, picture.limits)
        continue
      }
      when (val sized = sizedStill(toolchain.ffmpeg, picture.image, picture.orientation, fit)) {
        is OverlayPictureRead.Read -> {
          reads[ask] =
            ReadStill(ImageSource.ofOwnedBytes(sized.value), fit, PictureOrientation.Normal, picture.limits)
        }
        is OverlayPictureRead.Refused -> {
          return@withContext StillReads.Refused(unreadable(ask.source, sized.reason))
        }
        is OverlayPictureRead.Expired -> {
          return@withContext StillReads.Refused(sized.timedOut())
        }
      }
    }
    StillReads.Read(reads)
  }
}

internal fun heldOpenSizes(
  asks: List<StillAsk>,
  sizeOf: (MediaSource.Image) -> Size,
): List<Size> = asks.filter { it.fit == null }.map { sizeOf(it.source) }

internal fun allInputsOpenRefusal(
  held: List<Size>,
  ceiling: Long = PICTURE_PEAK_CEILING,
): FilmstripError? =
  if (held.sumOf { it.decodedBytes } >
    ceiling
  ) {
    FilmstripError.SourceNotExportable(FFMPEG_ALL_INPUTS_OPEN_LIMIT)
  } else {
    null
  }

internal fun sizedStill(
  ffmpeg: String,
  image: ImageSource,
  orientation: PictureOrientation,
  fit: Size,
  bytesRoot: BytesRoot = DEFAULT_BYTES_ROOT,
): OverlayPictureRead<ByteArray> {
  val named =
    pathOf(image)
      ?: try {
        bytesRoot.fileFor(MediaSource.ofOwnedBytes((image as ImageSource.Bytes).unsafeBytes()))
      } catch (unwritable: MediaBytesFileFailure) {
        return OverlayPictureRead.Refused(unwritable.toString())
      }
  val timeoutMillis = probeDeadline().inWholeMilliseconds
  val filter =
    (
      orientationNodes(orientation) + fitScale(fit.width, fit.height) +
        FilterNode("format", "pix_fmts" to "rgba")
    ).render()
  val command =
    listOf(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-noautorotate", "-threads", "1") +
      listOf("-i", named, "-frames:v", "1", "-vf", filter) +
      listOf("-c:v", "png", "-f", "image2pipe", "-")

  return ranToEnd(
    command,
    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis),
    timeoutMillis,
    null,
    { stream -> stream.readAllBytes().takeIf { it.isNotEmpty() } },
    { it },
  )
}

private fun pathOf(image: ImageSource): String? =
  when (val arm = image) {
    is ImageSource.Path -> arm.path
    is ImageSource.Uri -> filePathOf(arm.uri) ?: arm.uri
    is ImageSource.Bytes -> null
  }

private val Size.decodedBytes: Long get() = width.toLong() * height * BYTES_PER_TEXEL

private fun unreadable(
  source: MediaSource,
  reason: String,
): FilmstripError = FilmstripError.SourceUnreadable(source.describe(), reason)

private const val BYTES_PER_TEXEL = 4
private const val BYTES_PER_MEGABYTE = 1L shl 20
