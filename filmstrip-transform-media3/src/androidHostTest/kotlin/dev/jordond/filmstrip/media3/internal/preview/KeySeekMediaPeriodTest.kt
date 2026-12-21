package dev.jordond.filmstrip.media3.internal.preview

import androidx.media3.common.C
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class KeySeekMediaPeriodTest {
  private val reach = KeySeekReach()
  private val inner = RecordingPeriod()
  private val hold = SeekHold()
  private val period = KeySeekMediaPeriod(inner, reach, hold, PRIMARY)
  private val layer = KeySeekMediaPeriod(RecordingPeriod(), reach, hold, LAYER)

  @Test
  fun `a seek with no reach armed keeps the parameters the player asked with`() {
    period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.EXACT)

    inner.asked shouldBe SeekParameters.EXACT
  }

  @Test
  fun `an armed reach lets the source start decode that far after the position`() {
    reach.arm(750, PRIMARY)

    period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.EXACT)

    inner.asked shouldBe SeekParameters(0, 750)
  }

  @Test
  fun `a cleared reach goes back to the parameters the player asked with`() {
    reach.arm(750, PRIMARY)
    reach.clear()

    period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.CLOSEST_SYNC)

    inner.asked shouldBe SeekParameters.CLOSEST_SYNC
  }

  @Test
  fun `the reach holds for every seek until it is cleared`() {
    reach.arm(750, PRIMARY)

    repeat(2) { period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.EXACT) }

    inner.asks shouldBe listOf(SeekParameters(0, 750), SeekParameters(0, 750))
  }

  @Test
  fun `a reach armed for the primary leaves a layer's seek to the parameters the player asked with`() {
    reach.arm(HALF_GAP_US, PRIMARY)

    layer.getAdjustedSeekPositionUs(TWO_THIRDS_US, SeekParameters.EXACT) shouldBe TWO_THIRDS_US
    period.getAdjustedSeekPositionUs(TWO_THIRDS_US, SeekParameters.EXACT) shouldBe NEXT_SYNC_US
  }

  @Test
  fun `a reach of half a key gap reaches a key two thirds along and not one a third along`() {
    reach.arm(HALF_GAP_US, PRIMARY)

    period.getAdjustedSeekPositionUs(ONE_THIRD_US, SeekParameters.EXACT) shouldBe ONE_THIRD_US
    period.getAdjustedSeekPositionUs(TWO_THIRDS_US, SeekParameters.EXACT) shouldBe NEXT_SYNC_US
  }

  @Test
  fun `a source laid from no track never reads the reach`() {
    val untracked = KeySeekMediaPeriod(RecordingPeriod(), reach, hold, null)
    reach.arm(HALF_GAP_US, PRIMARY)

    untracked.getAdjustedSeekPositionUs(TWO_THIRDS_US, SeekParameters.EXACT) shouldBe TWO_THIRDS_US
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

  @Test
  fun `a held stream reads nothing and a released one reads on`() {
    val stream = selected().single().shouldNotBeNull()
    val holder = FormatHolder()
    val buffer = DecoderInputBuffer.newNoDataInstance()

    hold.hold()
    stream.readData(holder, buffer, 0) shouldBe C.RESULT_NOTHING_READ
    stream.isReady shouldBe false
    stream.skipData(POSITION_US) shouldBe 0
    hold.release()

    stream.readData(holder, buffer, 0) shouldBe C.RESULT_BUFFER_READ
    stream.isReady shouldBe true
    stream.skipData(POSITION_US) shouldBe SKIPPED
  }

  @Test
  fun `a stream the player retains goes back to the source unwrapped and comes out the same wrapper`() {
    val streams = selected()
    val first = streams.single()

    period.selectTracks(arrayOf(null), booleanArrayOf(true), streams, booleanArrayOf(false), 0)

    (inner.handedIn.single() === inner.stream) shouldBe true
    (streams.single() === first) shouldBe true
  }

  @Test
  fun `a held seek inside one key frame group adjusts each position to itself under the previous sync`() {
    hold.hold()

    val standing = period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.PREVIOUS_SYNC)
    val asked = period.getAdjustedSeekPositionUs(POSITION_US + IN_GROUP_US, SeekParameters.PREVIOUS_SYNC)

    standing shouldBe POSITION_US
    asked shouldBe POSITION_US + IN_GROUP_US
    inner.asks shouldBe emptyList()
  }

  @Test
  fun `a seek with no hold adjusts two positions in one key frame group to its sync sample`() {
    val standing = period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.PREVIOUS_SYNC)
    val asked = period.getAdjustedSeekPositionUs(POSITION_US + IN_GROUP_US, SeekParameters.PREVIOUS_SYNC)

    standing shouldBe SYNC_US
    asked shouldBe SYNC_US
  }

  @Test
  fun `an armed reach keeps its parameters while held`() {
    reach.arm(750, PRIMARY)
    hold.hold()

    period.getAdjustedSeekPositionUs(POSITION_US, SeekParameters.PREVIOUS_SYNC)

    inner.asked shouldBe SeekParameters(0, 750)
  }

  @Test
  fun `two holds stand until both are released`() {
    hold.hold()
    hold.hold()

    hold.release()
    hold.held shouldBe true
    hold.release()
    hold.held shouldBe false
  }

  private fun selected(): Array<SampleStream?> {
    val streams = arrayOfNulls<SampleStream>(1)
    period.selectTracks(arrayOf(null), booleanArrayOf(false), streams, booleanArrayOf(false), 0)
    return streams
  }

  private class RecordingStream : SampleStream {
    override fun isReady(): Boolean = true

    override fun maybeThrowError() = Unit

    override fun readData(
      formatHolder: FormatHolder,
      buffer: DecoderInputBuffer,
      readFlags: Int,
    ): Int = C.RESULT_BUFFER_READ

    override fun skipData(positionUs: Long): Int = SKIPPED
  }

  private class RecordingPeriod : MediaPeriod {
    val stream = RecordingStream()
    var handedIn: List<SampleStream?> = emptyList()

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
      return seekParameters.resolveSeekPositionUs(positionUs, SYNC_US, NEXT_SYNC_US)
    }

    override fun maybeThrowPrepareError() = Unit

    override fun getTrackGroups(): TrackGroupArray = TrackGroupArray.EMPTY

    override fun selectTracks(
      selections: Array<out ExoTrackSelection?>,
      mayRetainStreamFlags: BooleanArray,
      streams: Array<SampleStream?>,
      streamResetFlags: BooleanArray,
      positionUs: Long,
    ): Long {
      handedIn = streams.toList()
      streams[0] = stream
      return positionUs
    }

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
    const val IN_GROUP_US = 133_000L
    const val SYNC_US = 1_000_000L
    const val NEXT_SYNC_US = 2_000_000L
    const val HALF_GAP_US = (NEXT_SYNC_US - SYNC_US) / 2
    const val ONE_THIRD_US = SYNC_US + (NEXT_SYNC_US - SYNC_US) / 3
    const val TWO_THIRDS_US = SYNC_US + (NEXT_SYNC_US - SYNC_US) * 2 / 3
    const val PRIMARY = 0
    const val LAYER = 1
    const val SKIPPED = 3
  }
}
