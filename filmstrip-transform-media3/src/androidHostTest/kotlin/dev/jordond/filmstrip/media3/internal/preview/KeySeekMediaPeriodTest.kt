package dev.jordond.filmstrip.media3.internal.preview

import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class KeySeekMediaPeriodTest {
  private val reach = KeySeekReach()
  private val inner = RecordingPeriod()
  private val period = KeySeekMediaPeriod(inner, reach)

  @Test
  fun `a seek with no reach armed keeps the parameters the player asked with`() {
    period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.EXACT)

    inner.asked shouldBe SeekParameters.EXACT
  }

  @Test
  fun `an armed reach lets the source start decode that far after the position`() {
    reach.arm(750)

    period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.EXACT)

    inner.asked shouldBe SeekParameters(0, 750)
  }

  @Test
  fun `a cleared reach goes back to the parameters the player asked with`() {
    reach.arm(750)
    reach.clear()

    period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.CLOSEST_SYNC)

    inner.asked shouldBe SeekParameters.CLOSEST_SYNC
  }

  @Test
  fun `the reach holds for every seek until it is cleared`() {
    reach.arm(750)

    repeat(2) { period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.EXACT) }

    inner.asks shouldBe listOf(SeekParameters(0, 750), SeekParameters(0, 750))
  }

  @Test
  fun `the player hears the wrapper as the period that prepared`() {
    var prepared: MediaPeriod? = null

    period.prepare(
      object : MediaPeriod.Callback {
        override fun onPrepared(mediaPeriod: MediaPeriod) {
          prepared = mediaPeriod
        }

        override fun onContinueLoadingRequested(source: MediaPeriod) = Unit
      },
      0,
    )
    inner.callback?.onPrepared(inner)

    (prepared === period) shouldBe true
  }

  @Test
  fun `the player hears the wrapper as the period that asks to keep loading`() {
    var asked: MediaPeriod? = null

    period.prepare(
      object : MediaPeriod.Callback {
        override fun onPrepared(mediaPeriod: MediaPeriod) = Unit

        override fun onContinueLoadingRequested(source: MediaPeriod) {
          asked = source
        }
      },
      0,
    )
    inner.callback?.onContinueLoadingRequested(inner)

    (asked === period) shouldBe true
  }

  private class RecordingPeriod : MediaPeriod {
    val asks = mutableListOf<SeekParameters>()
    val asked: SeekParameters? get() = asks.lastOrNull()
    var callback: MediaPeriod.Callback? = null

    override fun prepare(
      callback: MediaPeriod.Callback,
      positionUs: Long,
    ) {
      this.callback = callback
    }

    override fun getAdjustedSeekPositionUs(
      positionUs: Long,
      seekParameters: SeekParameters,
    ): Long {
      asks += seekParameters
      return positionUs
    }

    override fun maybeThrowPrepareError() = Unit

    override fun getTrackGroups(): TrackGroupArray = TrackGroupArray.EMPTY

    override fun selectTracks(
      selections: Array<out ExoTrackSelection?>,
      mayRetainStreamFlags: BooleanArray,
      streams: Array<SampleStream?>,
      streamResetFlags: BooleanArray,
      positionUs: Long,
    ): Long = positionUs

    override fun discardBuffer(
      positionUs: Long,
      toKeyframe: Boolean,
    ) = Unit

    override fun readDiscontinuity(): Long = 0

    override fun seekToUs(positionUs: Long): Long = positionUs

    override fun getBufferedPositionUs(): Long = 0

    override fun getNextLoadPositionUs(): Long = 0

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = false

    override fun isLoading(): Boolean = false

    override fun reevaluateBuffer(positionUs: Long) = Unit
  }

  private companion object {
    const val POSITION_US = 1_766_000L
  }
}
