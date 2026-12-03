package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.filePathOf
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random

internal class Scratch private constructor(
  private val directory: Path,
) {
  private var counter = 0
  private val sidecars = mutableMapOf<String, String>()

  fun write(sidecar: Sidecar): String =
    sidecars.getOrPut(sidecar.placeholder) { write(sidecar.bytes, sidecar.extension) }

  fun materialise(image: ImageSource): String =
    when (val arm = image) {
      is ImageSource.Path -> arm.path
      is ImageSource.Uri -> filePathOf(arm.uri) ?: arm.uri
      is ImageSource.Bytes -> write(arm.unsafeBytes(), "png")
    }

  fun write(
    bytes: ByteArray,
    extension: String,
  ): String {
    val target = Path(directory, "asset${counter++}.$extension")
    SystemFileSystem.sink(target).buffered().use { it.write(bytes) }
    return target.toString()
  }

  fun delete() {
    runCatching {
      SystemFileSystem.list(directory).forEach { SystemFileSystem.delete(it, mustExist = false) }
      SystemFileSystem.delete(directory, mustExist = false)
    }
  }

  sealed interface SinkResult {
    class Ready(
      val path: String,
      val output: MediaOutput,
    ) : SinkResult

    class Refused(
      val error: FilmstripError,
    ) : SinkResult
  }

  companion object {
    fun create(root: Path = SystemTemporaryDirectory): Scratch {
      val directory = Path(root, "filmstrip-${Random.nextToken()}")
      SystemFileSystem.createDirectories(directory)
      if (SystemFileSystem.metadataOrNull(directory)?.isDirectory != true) {
        throw IOException("The scratch directory $directory could not be created.")
      }
      return Scratch(directory)
    }

    fun resolveSink(
      sink: MediaSink,
      extension: String,
    ): SinkResult =
      when (val arm = sink) {
        is MediaSink.Path -> {
          SinkResult.Ready(arm.path, MediaOutput.File(arm.path))
        }
        is MediaSink.Uri -> {
          val path = filePathOf(arm.uri) ?: arm.uri.takeIf { !it.contains("://") }
          if (path == null) {
            SinkResult.Refused(FilmstripError.SinkUnwritable(arm.uri, NOT_A_FILE_URL))
          } else {
            SinkResult.Ready(path, MediaOutput.Uri(arm.uri))
          }
        }
        is MediaSink.Temporary -> {
          val path = Path(SystemTemporaryDirectory, "filmstrip-export-${Random.nextToken()}.$extension").toString()
          SinkResult.Ready(path, MediaOutput.File(path))
        }
      }
  }
}

internal const val NOT_A_FILE_URL: String =
  "This backend writes to file URLs only. Copy the result out of a MediaSink.Temporary export to " +
    "reach anywhere else."

private fun Random.nextToken(): String = nextLong(0, Long.MAX_VALUE).toString(RADIX)

private const val RADIX = 36
