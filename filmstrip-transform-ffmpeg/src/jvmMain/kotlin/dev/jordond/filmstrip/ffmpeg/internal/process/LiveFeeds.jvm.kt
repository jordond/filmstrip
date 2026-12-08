package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.util.concurrent.atomic.AtomicBoolean

internal actual fun bindLiveFeeds(requests: List<LiveFeedRequest>): LiveBinding {
  val channels = mutableListOf<PrivateChannel>()
  repeat(requests.size) {
    val channel = PrivateChannel.bind()
    if (channel == null) {
      channels.forEach { it.close() }
      return LiveBinding.Refused(CHANNEL_REFUSED)
    }
    channels += channel
  }
  return LiveBinding.Bound(
    JvmLiveFeeds(requests.mapIndexed { index, request -> JvmLiveFeed(request, channels[index]) }),
  )
}

private class JvmLiveFeeds(
  private val feeds: List<JvmLiveFeed>,
) : LiveFeeds {
  private val started = AtomicBoolean(false)

  override fun urlOf(input: InputSource.Live): String = feeds.first { it.request.source === input }.url

  override fun start() {
    if (started.compareAndSet(false, true)) feeds.forEach { it.start() }
  }

  override fun failure(): String? = feeds.firstNotNullOfOrNull { it.failure }

  override fun close() {
    feeds.forEach { it.stop() }
    feeds.forEach { it.await() }
  }
}

private class JvmLiveFeed(
  val request: LiveFeedRequest,
  private val channel: PrivateChannel,
) {
  val url = channel.url

  @Volatile
  var failure: String? = null
    private set

  @Volatile
  private var stopping = false

  @Volatile
  private var connection: SocketChannel? = null

  private val thread =
    Thread(::run, "filmstrip-ffmpeg-live-${channel.directory.fileName}").apply { isDaemon = true }

  fun start() = thread.start()

  fun stop() {
    stopping = true
    runCatching { channel.close() }
    runCatching { connection?.close() }
  }

  fun await() {
    if (thread.isAlive) runCatching { thread.join(LIVE_STOP_GRACE_MILLIS) }
  }

  private fun run() {
    try {
      val socket = channel.accept(null)
      connection = socket
      if (socket != null && !stopping) {
        writePlanes(request, Channels.newOutputStream(socket), { stopping }, { readerGone(socket) })
      }
    } catch (failed: IOException) {
      if (!stopping) failure = failed.toString()
    } catch (failed: Throwable) {
      failure = failed.failureDetail()
    } finally {
      runCatching { channel.close() }
      runCatching { connection?.close() }
    }
  }
}

internal fun writePlanes(
  request: LiveFeedRequest,
  output: OutputStream,
  stopping: () -> Boolean,
  readerGone: () -> Boolean,
) {
  val input = request.source.input
  val chromaBytes = (input.width + 1) / 2 * ((input.height + 1) / 2) * 2
  val bytes = input.width * input.height + if (input.carriesChroma) chromaBytes else 0
  val chroma = ByteArray(if (input.carriesChroma) 0 else chromaBytes) { NEUTRAL_CHROMA }
  var tick = request.startTick
  while (!stopping()) {
    val plane = input.planeAt(tick)
    check(plane.size == bytes) { "A plane of ${input.key} holds ${plane.size} bytes, expected $bytes." }
    try {
      output.write(plane)
      output.write(chroma)
    } catch (failed: IOException) {
      if (stopping() || readerGone()) return
      throw failed
    }
    tick++
  }
}

internal fun readerGone(socket: SocketChannel): Boolean =
  try {
    socket.configureBlocking(false)
    socket.read(ByteBuffer.allocate(1)) == END_OF_STREAM
  } catch (_: IOException) {
    true
  }

private const val CHANNEL_REFUSED = "A private socket could not be bound"
private const val NEUTRAL_CHROMA: Byte = -128
private const val LIVE_STOP_GRACE_MILLIS = 1_000L
private const val END_OF_STREAM = -1
