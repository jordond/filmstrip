package dev.jordond.filmstrip.media

import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import java.nio.file.Path as NioPath

internal actual fun sha256Of(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal actual fun currentProcessId(): Int = ProcessHandle.current().pid().toInt()

internal actual fun isProcessRunning(id: Int): Boolean = ProcessHandle.of(id.toLong()).isPresent

private fun nioPath(path: Path): NioPath = NioPath.of(path.toString())

private fun views(path: NioPath): Set<String> = path.fileSystem.supportedFileAttributeViews()

private val processUser: UserPrincipal by lazy {
  val probe = Files.createTempFile("filmstrip-owner", null)
  try {
    Files.getOwner(probe)
  } finally {
    Files.deleteIfExists(probe)
  }
}

internal actual fun entryAt(path: Path): MediaBytesEntry? {
  val nio = nioPath(path)
  val attributes =
    try {
      Files.readAttributes(nio, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
      return null
    }
  return MediaBytesEntry(
    kind = entryKindOf(attributes),
    size = attributes.size(),
    ownedByUser = OWNER_VIEW !in views(nio) || Files.getOwner(nio, LinkOption.NOFOLLOW_LINKS) == processUser,
  )
}

internal fun entryKindOf(attributes: BasicFileAttributes): MediaBytesEntryKind =
  when {
    attributes.isSymbolicLink || attributes.isOther -> MediaBytesEntryKind.Other
    attributes.isDirectory -> MediaBytesEntryKind.Directory
    attributes.isRegularFile -> MediaBytesEntryKind.File
    else -> MediaBytesEntryKind.Other
  }

internal actual fun removeEntry(path: Path) {
  Files.deleteIfExists(nioPath(path))
}

internal actual fun moveOnto(
  source: Path,
  target: Path,
) {
  SystemFileSystem.atomicMove(source, target)
}

internal actual fun ensurePrivateDirectory(directory: Path) {
  val nio = nioPath(directory)
  val posix = POSIX_VIEW in views(nio)
  try {
    creatingThroughRaces(directory) {
      if (posix) {
        Files.createDirectories(nio, PosixFilePermissions.asFileAttribute(OWNER_ONLY))
      } else {
        Files.createDirectories(nio)
      }
    }
  } catch (_: FileAlreadyExistsException) {
  }
  val permissions =
    if (posix) {
      Files.readAttributes(nio, PosixFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).permissions()
    } else {
      null
    }
  privateDirectoryRefusal(entryAt(directory), permissions)?.let { reason -> throw IOException("$directory $reason") }
}

internal actual fun ensureRootDirectory(directory: Path) = ensurePrivateDirectory(directory)

internal actual fun makeOwnerOnlyDirectory(directory: Path) {
  val nio = nioPath(directory)
  if (POSIX_VIEW in views(nio.parent ?: nio)) {
    Files.createDirectory(nio, PosixFilePermissions.asFileAttribute(OWNER_ONLY))
  } else {
    Files.createDirectory(nio)
  }
}

internal fun privateDirectoryRefusal(
  entry: MediaBytesEntry?,
  permissions: Set<PosixFilePermission>?,
): String? =
  when {
    entry?.kind != MediaBytesEntryKind.Directory -> "is not a real directory."
    !entry.ownedByUser -> "belongs to another user."
    permissions != null && !OWNER_ONLY.containsAll(permissions) -> "can be reached by other users."
    else -> null
  }

internal actual typealias MediaBytesLock = ReentrantLock

private const val POSIX_VIEW = "posix"
private const val OWNER_VIEW = "owner"

private val OWNER_ONLY = PosixFilePermissions.fromString("rwx------")
