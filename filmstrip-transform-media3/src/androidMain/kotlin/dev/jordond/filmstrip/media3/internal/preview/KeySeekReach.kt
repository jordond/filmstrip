package dev.jordond.filmstrip.media3.internal.preview

import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * How far past a seek position a source may start decoding, for the seek in flight.
 *
 * A seek to a whole millisecond lands before a key frame stamped inside that millisecond, so the source would start
 * decode at the sync sample before it. While a reach is armed, every source built with this object starts decode at a
 * sync sample up to the reach after the position when there is one, and at the one before it otherwise.
 *
 * A source reads the position in its own time, under the clip's speed, so the reach is a length of source time too.
 *
 * It is armed and cleared on the player's thread and read on the playback thread.
 */
@InternalFilmstripApi
public class KeySeekReach {
  @Volatile
  private var armed: Long = NONE

  /**
   * The armed reach in microseconds, or 0 when none is.
   */
  public val reachUs: Long get() = armed.coerceAtLeast(0)

  /**
   * Arms a reach of [reachUs] microseconds of source time for the seeks that follow.
   */
  public fun arm(reachUs: Long) {
    armed = reachUs
  }

  /**
   * Clears the armed reach.
   */
  public fun clear() {
    armed = NONE
  }

  private companion object {
    const val NONE = 0L
  }
}

internal class KeySeekMediaSource(
  source: MediaSource,
  private val reach: KeySeekReach,
  private val hold: SeekHold,
) : WrappingMediaSource(source) {
  override fun createPeriod(
    id: MediaSource.MediaPeriodId,
    allocator: Allocator,
    startPositionUs: Long,
  ): MediaPeriod = KeySeekMediaPeriod(super.createPeriod(id, allocator, startPositionUs), reach, hold)

  override fun releasePeriod(mediaPeriod: MediaPeriod) {
    super.releasePeriod((mediaPeriod as? KeySeekMediaPeriod)?.period ?: mediaPeriod)
  }
}

internal class KeySeekMediaPeriod(
  val period: MediaPeriod,
  private val reach: KeySeekReach,
  private val hold: SeekHold,
) : MediaPeriod by period {
  override fun prepare(
    callback: MediaPeriod.Callback,
    positionUs: Long,
  ) {
    period.prepare(
      object : MediaPeriod.Callback {
        override fun onPrepared(mediaPeriod: MediaPeriod) = callback.onPrepared(this@KeySeekMediaPeriod)

        override fun onContinueLoadingRequested(source: MediaPeriod) =
          callback.onContinueLoadingRequested(this@KeySeekMediaPeriod)
      },
      positionUs,
    )
  }

  override fun getAdjustedSeekPositionUs(
    positionUs: Long,
    seekParameters: SeekParameters,
  ): Long {
    val reachUs = reach.reachUs
    if (reachUs > 0) return period.getAdjustedSeekPositionUs(positionUs, SeekParameters(0, reachUs))
    if (hold.held && seekParameters == SeekParameters.PREVIOUS_SYNC) return positionUs
    return period.getAdjustedSeekPositionUs(positionUs, seekParameters)
  }

  override fun selectTracks(
    selections: Array<out ExoTrackSelection?>,
    mayRetainStreamFlags: BooleanArray,
    streams: Array<SampleStream?>,
    streamResetFlags: BooleanArray,
    positionUs: Long,
  ): Long {
    val handed = streams.copyOf()
    val inner = Array(streams.size) { (handed[it] as? HeldSampleStream)?.stream ?: handed[it] }
    val startUs = period.selectTracks(selections, mayRetainStreamFlags, inner, streamResetFlags, positionUs)
    inner.forEachIndexed { index, stream ->
      val standing = (handed[index] as? HeldSampleStream)?.takeIf { it.stream === stream }
      streams[index] = standing ?: stream?.let { HeldSampleStream(it, hold) }
    }
    return startUs
  }
}
