package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class FakeEngineContractTest : PlayerEngineContractTest() {
  override fun createEngine(scope: CoroutineScope): EngineUnderTest = FakeEngineUnderTest(scope)

  override fun createFailingItem(scope: CoroutineScope): FailingItem {
    var refused = false
    val subject = FakeEngineUnderTest(scope) { !refused.also { refused = true } }
    return FailingItem(subject, fixture.cutInTwo(fixtureFrameRate), refusedAtLoad = true)
  }

  override val fixture: Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.ofPath("contract.mp4"), TimeRange.of(Duration.ZERO, 8.seconds))))),
    )

  override val bytesFixture: Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(ByteArray(1)), TimeRange.of(Duration.ZERO, 8.seconds))))),
    )

  override val unreadableFixture: Composition = FAKE_UNREADABLE

  override val claimsLiveParameterRedraw: Boolean = true

  override val fixtureFrameRate: FrameRate = FrameRate.of(FAKE_FRAME_RATE)

  override val reportsOutputFrame: Boolean = false

  override val stageableInterruptions: Set<Interruption> =
    Interruption.entries.toSet() - UNSTAGEABLE_INTERRUPTIONS
}
