package dev.jordond.filmstrip.media

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSLock
import platform.posix.ENOENT
import platform.posix.ESRCH
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.errno
import platform.posix.geteuid
import platform.posix.getpid
import platform.posix.kill
import platform.posix.lstat
import platform.posix.mkdir
import platform.posix.remove
import platform.posix.stat
import platform.posix.strerror

@OptIn(ExperimentalForeignApi::class)
internal actual fun sha256Of(bytes: ByteArray): ByteArray {
  val digest = ByteArray(CC_SHA256_DIGEST_LENGTH)
  val input = if (bytes.isEmpty()) ByteArray(1) else bytes
  input.usePinned { pinnedInput ->
    digest.usePinned { pinnedDigest ->
      CC_SHA256(pinnedInput.addressOf(0), bytes.size.convert(), pinnedDigest.addressOf(0).reinterpret<UByteVar>())
    }
  }
  return digest
}

internal actual fun currentProcessId(): Int = getpid()

@OptIn(ExperimentalForeignApi::class)
internal actual fun isProcessRunning(id: Int): Boolean = kill(id, 0) == 0 || errno != ESRCH

@OptIn(ExperimentalForeignApi::class)
internal actual fun entryAt(path: Path): MediaBytesEntry? =
  memScoped {
    val status = alloc<stat>()
    if (lstat(path.toString(), status.ptr) != 0) {
      if (errno == ENOENT) return null
      throw IOException("$path can't be read: ${strerror(errno)?.toKString()}")
    }
    val kind =
      when (status.st_mode.toInt() and S_IFMT) {
        S_IFDIR -> MediaBytesEntryKind.Directory
        S_IFREG -> MediaBytesEntryKind.File
        else -> MediaBytesEntryKind.Other
      }
    MediaBytesEntry(
      kind,
      status.st_size,
      status.st_uid == geteuid(),
      reachableByOthers = (status.st_mode.toInt() and OTHERS_MODE) != 0,
    )
  }

internal actual fun removeEntry(path: Path) {
  remove(path.toString())
}

internal actual fun moveOnto(
  source: Path,
  target: Path,
) {
  SystemFileSystem.atomicMove(source, target)
}

internal actual fun ensurePrivateDirectory(directory: Path) = ensureOwnerOnlyDirectory(directory)

internal actual fun ensureRootDirectory(directory: Path) = ensureExistingOrOwnerOnly(directory)

@OptIn(ExperimentalForeignApi::class)
internal actual fun makeOwnerOnlyDirectory(directory: Path) {
  if (mkdir(directory.toString(), OWNER_ONLY_MODE.convert()) != 0) {
    throw IOException("$directory can't be made: ${strerror(errno)?.toKString()}")
  }
}

private const val OWNER_ONLY_MODE = 448
private const val OTHERS_MODE = 63

internal actual class MediaBytesLock actual constructor() {
  private val lock = NSLock()

  actual fun lock() = lock.lock()

  actual fun unlock() = lock.unlock()
}
