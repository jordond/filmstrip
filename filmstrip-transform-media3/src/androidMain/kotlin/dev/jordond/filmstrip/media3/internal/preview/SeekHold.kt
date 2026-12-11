package dev.jordond.filmstrip.media3.internal.preview

import androidx.media3.common.C
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.SampleStream
import dev.jordond.filmstrip.InternalFilmstripApi
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps a preview's sources from handing its decoders anything while a seek is on its way to the playback thread.
 *
 * While it is held, every source built with this object reads as having no sample ready, and a seek starts decode
 * at a sync sample even when it lands in the key frame group the player is already in. Each [hold] is undone by one
 * [release], so the hold stands until every seek that took it has let go.
 *
 * It is held on the player's thread, released on the playback thread and read there.
 */
@InternalFilmstripApi
public class SeekHold {
  private val holds = AtomicInteger(0)

  /**
   * Whether a seek holds the sources now.
   */
  public val held: Boolean get() = holds.get() > 0

  /**
   * Holds the sources for one seek.
   */
  public fun hold() {
    holds.incrementAndGet()
  }

  /**
   * Lets go of one seek's hold.
   */
  public fun release() {
    holds.updateAndGet { (it - 1).coerceAtLeast(0) }
  }
}

internal class HeldSampleStream(
  val stream: SampleStream,
  private val hold: SeekHold,
) : SampleStream {
  override fun isReady(): Boolean = !hold.held && stream.isReady

  override fun maybeThrowError() {
    stream.maybeThrowError()
  }

  override fun readData(
    formatHolder: FormatHolder,
    buffer: DecoderInputBuffer,
    readFlags: Int,
  ): Int = if (hold.held) C.RESULT_NOTHING_READ else stream.readData(formatHolder, buffer, readFlags)

  override fun skipData(positionUs: Long): Int = if (hold.held) 0 else stream.skipData(positionUs)

  override fun getFlags(): Int = stream.flags
}
