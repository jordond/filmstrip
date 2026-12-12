package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.ffmpeg.internal.lowering.LIVE_PROTOCOL
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.StandardProtocolFamily
import java.net.StandardSocketOptions
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException

internal interface MotionChannel {
  val url: String

  fun accept(): MotionConnection?

  fun close()
}

internal class MotionConnection(
  val socket: SocketChannel,
  val output: OutputStream,
)

internal class MotionChannels(
  val channels: List<MotionChannel>,
  val secret: ProcessSecret? = null,
)

internal fun bindMotionChannels(
  toolchain: Toolchain,
  count: Int,
  bindUnix: (Int) -> MotionChannels? = ::bindUnixMotion,
): MotionChannels? =
  when {
    toolchain.hasInputProtocol(LIVE_PROTOCOL) -> bindUnix(count)
    toolchain.readsLoopback() -> bindLoopbackMotion(count)
    else -> null
  }

internal fun bindUnixMotion(count: Int): MotionChannels? {
  val bound = List(count) { UnixMotionChannel.bind() }
  val channels = bound.filterNotNull()
  if (channels.size == count) return MotionChannels(channels)
  channels.forEach { it.close() }
  return null
}

internal fun bindLoopbackMotion(count: Int): MotionChannels? {
  val token = ByteArray(TOKEN_BYTES).also(SecureRandom()::nextBytes).toHexString()
  return try {
    val server = ServerSocketChannel.open(StandardProtocolFamily.INET)
    try {
      server.bind(InetSocketAddress(InetAddress.getByAddress(LOOPBACK), 0))
    } catch (failed: IOException) {
      runCatching { server.close() }
      throw failed
    }
    val gateway = "http://127.0.0.1:${server.socket().localPort}/$token/"
    MotionChannels(LoopbackDoor(server, token, count).channels, ProcessSecret(GATEWAY_VARIABLE, gateway, token))
  } catch (_: IOException) {
    null
  }
}

internal fun Toolchain.carriesMotion(): Boolean = hasInputProtocol(LIVE_PROTOCOL) || readsLoopback()

private fun Toolchain.readsLoopback(): Boolean = LOOPBACK_PROTOCOLS.all(::hasInputProtocol)

internal class UnixMotionChannel private constructor(
  private val channel: PrivateChannel,
) : MotionChannel {
  override val url: String = channel.url

  override fun accept(): MotionConnection? =
    channel.accept(null)?.let { MotionConnection(it, Channels.newOutputStream(it)) }

  override fun close() = channel.close()

  companion object {
    fun bind(): UnixMotionChannel? = PrivateChannel.bind()?.let(::UnixMotionChannel)
  }
}

private class LoopbackMotionChannel(
  val index: Int,
  private val onClose: () -> Unit,
) : MotionChannel {
  override val url: String = "$GATEWAY_URL$index"

  @Volatile
  var isClosed = false
    private set

  private val reader = CompletableFuture<SocketChannel?>()

  fun admit(caller: SocketChannel): Boolean = reader.complete(caller)

  fun fail(cause: IOException) {
    reader.completeExceptionally(cause)
  }

  override fun accept(): MotionConnection? {
    val caller =
      try {
        reader.get()
      } catch (failed: ExecutionException) {
        throw failed.cause ?: failed
      } ?: return null
    val output = Channels.newOutputStream(caller)
    output.write(FOUND)
    return MotionConnection(caller, ChunkedOutput(output))
  }

  override fun close() {
    if (!reader.complete(null)) runCatching { reader.get()?.close() }
    isClosed = true
    onClose()
  }
}

private class LoopbackDoor(
  private val server: ServerSocketChannel,
  private val token: String,
  count: Int,
) {
  val channels = List(count) { LoopbackMotionChannel(it, ::shut) }

  private val callers = ConcurrentHashMap.newKeySet<SocketChannel>()

  private val doors = List(DOORS) { Thread(::listen, DOOR_THREAD).apply { isDaemon = true } }

  init {
    doors.forEach { it.start() }
  }

  private fun listen() {
    try {
      while (true) answer(server.accept())
    } catch (failed: IOException) {
      channels.forEach { it.fail(failed) }
    }
  }

  private fun shut() {
    if (!channels.all { it.isClosed }) return
    runCatching { server.close() }
    callers.forEach { runCatching { it.close() } }
    doors.filter { it != Thread.currentThread() }.forEach { it.join() }
  }

  private fun answer(caller: SocketChannel) {
    callers += caller
    var admitted = false
    try {
      admitted = channelAskedFor(caller)?.let { channel ->
        caller.setOption(StandardSocketOptions.SO_SNDBUF, SEND_BUFFER)
        channel.admit(caller)
      } == true
      if (!admitted) Channels.newOutputStream(caller).write(NOT_FOUND)
    } catch (_: Exception) {
      return
    } finally {
      if (!admitted) runCatching { caller.close() }
      callers -= caller
    }
  }

  private fun channelAskedFor(caller: SocketChannel): LoopbackMotionChannel? {
    val request = requestOf(caller) ?: return null
    val line = request.lineSequence().first().split(' ')
    if (line.size != REQUEST_PARTS || line[0] != "GET") return null
    val path = line[1].toByteArray()
    return channels.firstOrNull { MessageDigest.isEqual(path, "/$token/$GATEWAY_PROTOCOL/${it.index}".toByteArray()) }
  }

  private fun requestOf(caller: SocketChannel): String? {
    val socket = caller.socket()
    val input = socket.getInputStream()
    val deadline = System.nanoTime() + REQUEST_MILLIS * NANOS_PER_MILLI
    val request = StringBuilder()
    while (!request.endsWith(BLANK_LINE)) {
      val left = (deadline - System.nanoTime()) / NANOS_PER_MILLI
      if (left <= 0 || request.length >= MAX_REQUEST) return null
      socket.soTimeout = left.toInt()
      val byte = input.read()
      if (byte < 0) return null
      request.append(byte.toChar())
    }
    socket.soTimeout = 0
    return request.toString()
  }
}

private class ChunkedOutput(
  private val output: OutputStream,
) : OutputStream() {
  override fun write(byte: Int) = write(byteArrayOf(byte.toByte()))

  override fun write(
    bytes: ByteArray,
    offset: Int,
    length: Int,
  ) {
    if (length == 0) return
    output.write("${length.toString(HEX)}\r\n".toByteArray())
    output.write(bytes, offset, length)
    output.write(LINE_END)
  }

  override fun close() {
    output.use { it.write(LAST_CHUNK) }
  }
}

internal const val HTTP_PROTOCOL: String = "http"
internal const val GATEWAY_PROTOCOL: String = "ipfs"
internal const val GATEWAY_URL: String = "$GATEWAY_PROTOCOL://"
internal val LOOPBACK_PROTOCOLS: Set<String> = setOf(HTTP_PROTOCOL, GATEWAY_PROTOCOL)

private val LOOPBACK = byteArrayOf(127, 0, 0, 1)
private val LINE_END = "\r\n".toByteArray()
private val LAST_CHUNK = "0\r\n\r\n".toByteArray()
private val FOUND =
  (
    "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
      "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
  ).toByteArray()
private val NOT_FOUND = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
private const val BLANK_LINE = "\r\n\r\n"
private const val DOOR_THREAD = "filmstrip-ffmpeg-motion-door"
private const val DOORS = 8
private const val GATEWAY_VARIABLE = "IPFS_GATEWAY"
private const val HEX = 16
private const val MAX_REQUEST = 8_192
private const val NANOS_PER_MILLI = 1_000_000L
private const val REQUEST_MILLIS = 2_000L
private const val REQUEST_PARTS = 3
private const val SEND_BUFFER = 64 * 1024
private const val TOKEN_BYTES = 32
