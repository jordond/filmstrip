package dev.jordond.filmstrip.ffmpeg.internal.process

import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions

internal class PrivateChannel private constructor(
  val directory: Path,
  private val socket: Path,
  private val server: ServerSocketChannel,
) {
  val url: String = "$UNIX_SCHEME$socket"

  @Volatile
  private var waiting: Selector? = null

  fun accept(timeoutMillis: Long?): SocketChannel? {
    server.configureBlocking(false)
    val accepted =
      Selector.open().use { selector ->
        waiting = selector
        server.register(selector, SelectionKey.OP_ACCEPT)
        val ready = if (timeoutMillis == null) selector.select() else selector.select(timeoutMillis)
        if (ready == 0) null else server.accept()
      }
    close()
    return accepted
  }

  fun close() {
    runCatching { server.close() }
    runCatching { waiting?.wakeup() }
    runCatching { Files.deleteIfExists(socket) }
    runCatching { Files.deleteIfExists(directory) }
  }

  companion object {
    fun bind(root: Path? = null): PrivateChannel? {
      val directory =
        try {
          if (root == null) {
            Files.createTempDirectory(DIRECTORY_PREFIX, *ownerOnly())
          } else {
            Files.createTempDirectory(root, DIRECTORY_PREFIX, *ownerOnly())
          }
        } catch (_: IOException) {
          return null
        } catch (_: SecurityException) {
          return null
        }
      val socket = directory.resolve(SOCKET_NAME)
      if (socket.toString().toByteArray().size > MAX_SOCKET_PATH_BYTES) {
        runCatching { Files.deleteIfExists(directory) }
        return null
      }
      return try {
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        try {
          server.bind(UnixDomainSocketAddress.of(socket), ONE_CONNECTION)
        } catch (failed: IOException) {
          runCatching { server.close() }
          throw failed
        }
        PrivateChannel(directory, socket, server)
      } catch (_: IOException) {
        runCatching { Files.deleteIfExists(socket) }
        runCatching { Files.deleteIfExists(directory) }
        null
      } catch (_: UnsupportedOperationException) {
        runCatching { Files.deleteIfExists(directory) }
        null
      }
    }
  }
}

private fun ownerOnly(): Array<FileAttribute<*>> =
  if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
    arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
  } else {
    emptyArray()
  }

internal const val UNIX_SCHEME = "unix:"
private const val DIRECTORY_PREFIX = "fs-"
private const val SOCKET_NAME = "s"
private const val MAX_SOCKET_PATH_BYTES = 100
private const val ONE_CONNECTION = 1
