package dev.jordond.filmstrip.ffmpeg.internal.preview

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LIVE_PROTOCOL
import dev.jordond.filmstrip.ffmpeg.internal.process.PrivateChannel
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Path

/**
 * The sample rate of the audio a preview writes, which is the one a Java Sound line plays at.
 *
 * Every source is converted to it, so the file keeps its own rate in an export.
 */
@InternalFilmstripApi
public val JAVA_SOUND_LINE_RATE: Int = 48_000

/**
 * The channel count of the audio a preview writes, which is the one a Java Sound line plays.
 *
 * Every source is converted to it, so the file keeps its own layout in an export.
 */
@InternalFilmstripApi
public val PREVIEW_AUDIO_CHANNELS: Int = 2

/**
 * The mix an export of the same edit writes, converted to signed 16 bit little endian PCM at [JAVA_SOUND_LINE_RATE]
 * and [PREVIEW_AUDIO_CHANNELS] channels, and read as it comes off the preview process.
 *
 * The first sample is the one at [PreviewStream.startPosition]. The file keeps its own rate and layout in an export,
 * and ffmpeg converts it here.
 */
@InternalFilmstripApi
public interface PreviewAudioStream {
  /**
   * Reads the next bytes into [buffer], suspending until some arrive.
   *
   * @return How many bytes were read, or -1 once the stream ended or was closed.
   */
  public suspend fun read(buffer: ByteArray): Int

  /**
   * Stops reading and releases the connection.
   *
   * Calling it again does nothing.
   */
  public fun close()
}

internal fun Toolchain.carriesPreviewAudio(): Boolean = hasInputProtocol(LIVE_PROTOCOL)

internal fun Toolchain.offersPreviewAudio(binds: () -> Boolean): Boolean = carriesPreviewAudio() && binds()

internal class PreviewAudioFeed private constructor(
  private val channel: PrivateChannel,
) : PreviewAudioStream {
  val url: String = channel.url

  private val lock = Any()
  private var connection: SocketChannel? = null
  private var closed = false

  override suspend fun read(buffer: ByteArray): Int =
    withContext(Dispatchers.IO) {
      try {
        val socket = connection ?: accept() ?: return@withContext END_OF_STREAM
        socket.read(ByteBuffer.wrap(buffer))
      } catch (_: IOException) {
        END_OF_STREAM
      }
    }

  override fun close() {
    synchronized(lock) {
      closed = true
      channel.close()
      runCatching { connection?.close() }
    }
  }

  private fun accept(): SocketChannel? {
    val socket = channel.accept(null) ?: return null
    synchronized(lock) {
      if (closed) {
        runCatching { socket.close() }
        return null
      }
      connection = socket
    }
    return socket
  }

  companion object {
    fun bind(root: Path? = null): PreviewAudioFeed? = PrivateChannel.bind(root)?.let(::PreviewAudioFeed)

    fun canBind(root: Path? = null): Boolean = bind(root)?.also { it.close() } != null
  }
}

private const val END_OF_STREAM = -1
