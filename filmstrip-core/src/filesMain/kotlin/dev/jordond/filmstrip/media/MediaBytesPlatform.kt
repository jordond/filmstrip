package dev.jordond.filmstrip.media

import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal expect fun sha256Of(bytes: ByteArray): ByteArray

internal expect fun currentProcessId(): Int

internal expect fun isProcessRunning(id: Int): Boolean

internal enum class MediaBytesEntryKind {
  Directory,
  File,

  Other,
}

internal class MediaBytesEntry(
  val kind: MediaBytesEntryKind,
  val size: Long,
  val ownedByUser: Boolean,
) {
  fun isWholeFile(expected: Long): Boolean = kind == MediaBytesEntryKind.File && ownedByUser && size == expected
}

internal expect fun entryAt(path: Path): MediaBytesEntry?

internal expect fun removeEntry(path: Path)

internal expect fun moveOnto(
  source: Path,
  target: Path,
)

internal expect fun ensurePrivateDirectory(directory: Path)

internal fun creatingThroughRaces(
  directory: Path,
  create: () -> Unit,
) {
  val started = TimeSource.Monotonic.markNow()
  while (true) {
    try {
      create()
      return
    } catch (failure: IOException) {
      val inTheWay = entryAt(directory)?.let { it.kind != MediaBytesEntryKind.Directory } == true
      if (inTheWay || started.elapsedNow() >= DIRECTORY_RACE_BOUND) throw failure
    }
  }
}

private val DIRECTORY_RACE_BOUND = 1.seconds

internal expect class MediaBytesLock() {
  fun lock()

  fun unlock()
}
