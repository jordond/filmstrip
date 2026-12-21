package dev.jordond.filmstrip.still

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.geometry.MAX_STILL_FRAME
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.geometry.frameWithin
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.media.sinkParentRefusal
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.math.roundToInt
import kotlin.random.Random

internal fun stillSizeOf(
  source: Size,
  heightPx: Int?,
): Size {
  require(heightPx == null || heightPx > 0) { "A still height has to be positive or null, got $heightPx." }
  val target =
    if (heightPx == null || source.width <= 0 || source.height <= 0 || heightPx == source.height) {
      source
    } else {
      val width = (source.width.toDouble() * heightPx / source.height).roundToInt()
      Size(width.coerceAtLeast(1), heightPx)
    }
  return frameWithin(target, MAX_STILL_FRAME)
}

internal val StillSpec.qualityPercent: Int
  get() = quality.coerceIn(MIN_QUALITY, MAX_QUALITY)

internal val StillSpec.qualityFraction: Double
  get() = qualityPercent / MAX_QUALITY.toDouble()

internal val StillFormat.mimeType: String
  get() =
    when (this) {
      StillFormat.Png -> "image/png"
      StillFormat.Jpeg -> "image/jpeg"
      StillFormat.Webp -> "image/webp"
    }

internal val StillFormat.fileExtension: String
  get() =
    when (this) {
      StillFormat.Png -> "png"
      StillFormat.Jpeg -> "jpg"
      StillFormat.Webp -> "webp"
    }

internal fun unsupportedStillFormat(
  format: StillFormat,
  target: String,
): FilmstripError.UnsupportedStillFormat =
  FilmstripError.UnsupportedStillFormat(
    format = format,
    message =
      "$target cannot write $format. Ask for ${StillFormat.Png} or ${StillFormat.Jpeg} instead, " +
        "which every target writes.",
  )

internal expect suspend fun PlatformImage.encode(
  spec: StillSpec,
  size: Size,
): StillBytes

internal expect suspend fun writeStill(
  bytes: ByteArray,
  to: MediaSink,
  format: StillFormat,
): StillWrite

internal sealed interface StillWrite {
  class Success(
    val output: MediaOutput,
  ) : StillWrite

  class Failure(
    val error: FilmstripError,
  ) : StillWrite
}

internal fun writeStillFile(
  bytes: ByteArray,
  path: String,
  reported: MediaOutput,
): StillWrite {
  sinkParentRefusal(path)?.let { return StillWrite.Failure(it) }

  val target = Path(path)
  return try {
    SystemFileSystem.sink(target).buffered().use { it.write(bytes) }
    StillWrite.Success(reported)
  } catch (failure: IOException) {
    SystemFileSystem.delete(target, mustExist = false)
    StillWrite.Failure(FilmstripError.SinkUnwritable(path, failure.message ?: UNWRITABLE))
  }
}

internal inline fun writeStillToFiles(
  bytes: ByteArray,
  to: MediaSink,
  temporaryPath: () -> String,
  writeUri: (uri: String) -> StillWrite,
): StillWrite =
  when (val arm = to) {
    is MediaSink.Path -> {
      writeStillFile(bytes, arm.path, MediaOutput.File(arm.path))
    }
    is MediaSink.Temporary -> {
      val path = temporaryPath()
      writeStillFile(bytes, path, MediaOutput.File(path))
    }
    is MediaSink.Uri -> {
      writeUri(arm.uri)
    }
  }

internal fun writeStillFileUrl(
  bytes: ByteArray,
  uri: String,
  path: String?,
): StillWrite =
  if (path == null) {
    StillWrite.Failure(FilmstripError.SinkUnwritable(uri, NOT_A_FILE_URL))
  } else {
    writeStillFile(bytes, path, MediaOutput.Uri(uri))
  }

internal fun closedFrame(): FilmstripError =
  FilmstripError.SourceUnreadable("PlatformImage", "The frame has been closed.")

internal const val NOT_A_FILE_URL: String = "This target writes to file URLs only."

internal fun temporaryStillPath(format: StillFormat): String =
  Path(SystemTemporaryDirectory, "filmstrip-still-${randomToken()}.${format.fileExtension}").toString()

internal fun temporaryStillName(format: StillFormat): String =
  "filmstrip-still-${randomToken()}.${format.fileExtension}"

private fun randomToken(): String = Random.nextLong(0, Long.MAX_VALUE).toString(RADIX)

private const val RADIX = 36

private const val MIN_QUALITY = 0

private const val MAX_QUALITY = 100

private const val UNWRITABLE = "The destination could not be written."
