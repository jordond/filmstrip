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
  val reachableByOthers: Boolean = false,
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

internal expect fun ensureRootDirectory(directory: Path)

internal expect fun makeOwnerOnlyDirectory(directory: Path)

internal fun ensureOwnerOnlyDirectory(directory: Path) {
  if (entryAt(directory) == null) createOwnerOnly(directory)
  ownerOnlyRefusal(entryAt(directory))?.let { reason -> throw IOException("$directory $reason") }
}

internal fun ensureExistingOrOwnerOnly(directory: Path) {
  if (entryAt(directory)?.kind != MediaBytesEntryKind.Directory) ensurePrivateDirectory(directory)
}

internal fun ownerOnlyRefusal(entry: MediaBytesEntry?): String? =
  when {
    entry?.kind != MediaBytesEntryKind.Directory -> "is not a real directory."
    !entry.ownedByUser -> "belongs to another user."
    entry.reachableByOthers -> "can be reached by other users."
    else -> null
  }

private fun createOwnerOnly(directory: Path) {
  directory.parent?.takeIf { entryAt(it) == null }?.let(::createOwnerOnly)
  creatingThroughRaces(directory) {
    try {
      makeOwnerOnlyDirectory(directory)
    } catch (failure: IOException) {
      if (entryAt(directory) == null) throw failure
    }
  }
}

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
