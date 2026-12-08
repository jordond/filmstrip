package dev.jordond.filmstrip.media

import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.io.files.Path
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock

internal actual fun sha256Of(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal actual fun currentProcessId(): Int = Process.myPid()

internal actual fun isProcessRunning(id: Int): Boolean =
  try {
    Os.kill(id, 0)
    true
  } catch (failure: ErrnoException) {
    failure.errno != OsConstants.ESRCH
  }

internal actual fun entryAt(path: Path): MediaBytesEntry? {
  val status =
    try {
      Os.lstat(path.toString())
    } catch (failure: ErrnoException) {
      if (failure.errno == OsConstants.ENOENT) return null
      throw failure.rethrowAsIOException()
    }
  val kind =
    when {
      OsConstants.S_ISDIR(status.st_mode) -> MediaBytesEntryKind.Directory
      OsConstants.S_ISREG(status.st_mode) -> MediaBytesEntryKind.File
      else -> MediaBytesEntryKind.Other
    }
  return MediaBytesEntry(
    kind,
    status.st_size,
    status.st_uid == Os.geteuid(),
    reachableByOthers = (status.st_mode and (OsConstants.S_IRWXG or OsConstants.S_IRWXO)) != 0,
  )
}

internal actual fun removeEntry(path: Path) {
  try {
    Os.remove(path.toString())
  } catch (failure: ErrnoException) {
    throw failure.rethrowAsIOException()
  }
}

internal actual fun moveOnto(
  source: Path,
  target: Path,
) {
  val moved = File(source.toString()).renameTo(File(target.toString()))
  if (!moved) throw IOException("Could not move $source onto $target.")
}

internal actual fun ensurePrivateDirectory(directory: Path) = ensureOwnerOnlyDirectory(directory)

internal actual fun ensureRootDirectory(directory: Path) = ensureExistingOrOwnerOnly(directory)

internal actual fun makeOwnerOnlyDirectory(directory: Path) {
  try {
    Os.mkdir(directory.toString(), OsConstants.S_IRWXU)
  } catch (failure: ErrnoException) {
    throw failure.rethrowAsIOException()
  }
}

internal actual typealias MediaBytesLock = ReentrantLock
