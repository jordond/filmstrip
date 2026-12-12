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
 * decode at the sync sample before it. While a reach is armed, every source it was armed for starts decode at a
 * sync sample up to the reach after the position when there is one, and at the one before it otherwise.
 *
 * A source reads the position in its own time, under the clip's speed, so the reach is a length of source time too.
 * Only the sources laid from the track the reach was armed for read it, since another track's clip plays its own
 * source at its own speed.
 *
 * It is armed and cleared on the player's thread and read on the playback thread.
 */
@InternalFilmstripApi
public class KeySeekReach {
  @Volatile
  private var armed: Armed? = null

  /**
   * The reach in microseconds a source laid from [track] reads, or 0 when none is armed for it.
   *
   * @param track The index of the track the source's clip was laid from, or null for a source laid from no clip.
   */
  public fun reachUsFor(track: Int?): Long = armed?.takeIf { it.track == track }?.reachUs?.coerceAtLeast(0) ?: 0

  /**
   * Arms a reach of [reachUs] microseconds of source time for the seeks that follow, read by the sources laid from
   * [track].
   *
   * @param reachUs How far past a seek position the sources may start decoding.
   * @param track The index of the track whose clip the reach was read from.
   */
  public fun arm(
    reachUs: Long,
    track: Int,
  ) {
    armed = Armed(reachUs, track)
  }

  /**
   * Clears the armed reach.
   */
  public fun clear() {
    armed = null
  }

  private class Armed(
    val reachUs: Long,
    val track: Int,
  )
}

internal class KeySeekMediaSource(
  source: MediaSource,
  private val reach: KeySeekReach,
  private val hold: SeekHold,
  private val track: Int?,
) : WrappingMediaSource(source) {
  override fun createPeriod(
    id: MediaSource.MediaPeriodId,
    allocator: Allocator,
    startPositionUs: Long,
  ): MediaPeriod = KeySeekMediaPeriod(super.createPeriod(id, allocator, startPositionUs), reach, hold, track)

  override fun releasePeriod(mediaPeriod: MediaPeriod) {
    super.releasePeriod((mediaPeriod as? KeySeekMediaPeriod)?.period ?: mediaPeriod)
  }
}

internal class KeySeekMediaPeriod(
  val period: MediaPeriod,
  private val reach: KeySeekReach,
  private val hold: SeekHold,
  private val track: Int?,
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
    val reachUs = reach.reachUsFor(track)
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
