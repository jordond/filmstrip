package dev.jordond.filmstrip.ffmpeg.internal.process

import kotlinx.io.files.Path
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions

internal actual fun createPrivateDirectory(root: Path): Path {
  val directory = Paths.get(root.toString())
  Files.createDirectories(directory)
  return Path(Files.createTempDirectory(directory, PREFIX, *ownerOnly("rwx------")).toString())
}

internal actual fun createPrivateFile(
  root: Path,
  prefix: String,
  extension: String,
): Path {
  val directory = Paths.get(root.toString())
  Files.createDirectories(directory)
  return Path(Files.createTempFile(directory, prefix, ".$extension", *ownerOnly("rw-------")).toString())
}

private fun ownerOnly(mode: String): Array<FileAttribute<*>> =
  if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
    arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode)))
  } else {
    emptyArray()
  }

private const val PREFIX = "filmstrip-"
