package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.media.MediaBytesFile
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

internal class BytesRoot(
  private val named: String,
  fallback: (() -> String)? = null,
) {
  private val fallbackRoot: Lazy<String>? = fallback?.let { lazy(it) }

  @Volatile
  private var namedRefused = false

  fun fileFor(source: MediaSource.Bytes): String {
    if (namedRefused) return MediaBytesFile.fileFor(checkNotNull(fallbackRoot).value, source)
    return try {
      MediaBytesFile.fileFor(named, source)
    } catch (refused: MediaBytesFileFailure) {
      val root = fallbackRootOr(refused)
      MediaBytesFile.fileFor(root, source).also { namedRefused = true }
    }
  }

  private fun fallbackRootOr(refused: MediaBytesFileFailure): String {
    val fallback = fallbackRoot ?: throw refused
    return try {
      fallback.value
    } catch (failure: Exception) {
      refused.addSuppressed(failure)
      throw refused
    }
  }
}

internal val DEFAULT_BYTES_ROOT: BytesRoot =
  BytesRoot(
    named = Path(SystemTemporaryDirectory, "filmstrip-${System.getProperty("user.name")}").toString(),
    fallback = ::freshPrivateRoot,
  )

@OptIn(ExperimentalPathApi::class)
internal fun freshPrivateRoot(): String {
  val root = Files.createTempDirectory("filmstrip-${System.getProperty("user.name")}-")
  Runtime.getRuntime().addShutdownHook(
    thread(start = false, name = "filmstrip-bytes-root") {
      try {
        root.deleteRecursively()
      } catch (_: IOException) {
      }
    },
  )
  return root.toString()
}
