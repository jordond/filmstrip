package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.contract.EngineUnderTest
import dev.jordond.filmstrip.player.contract.FailingItem
import dev.jordond.filmstrip.player.contract.Interruption
import dev.jordond.filmstrip.player.contract.PlayerEngineContractTest
import dev.jordond.filmstrip.player.contract.cutInTwo
import dev.jordond.filmstrip.player.internal.NEAREST_SEEK_TOLERANCE
import kotlinx.coroutines.CoroutineScope
import platform.AppKit.NSWorkspace
import platform.AppKit.NSWorkspaceWillSleepNotification
import kotlin.time.Duration

class AppleEngineContractMediaTest : PlayerEngineContractTest() {
  init {
    pumpMainRunLoopDuringContracts()
  }

  override fun createEngine(scope: CoroutineScope): EngineUnderTest =
    AppleEngineUnderTest(scope) { _, _ -> stageSleep() }

  override fun createFailingItem(scope: CoroutineScope): FailingItem =
    FailingItem(appleEngineFailingItsFirstItem(scope), fixture.cutInTwo(fixtureFrameRate))

  override val fixture: Composition = appleFixtureComposition()

  override val bytesFixture: Composition = appleFixtureBytesComposition()

  override val claimsLiveParameterRedraw: Boolean = true

  override val fixtureFrameRate: FrameRate = FrameRate.of(FIXTURE_FRAME_RATE)

  override val relaxedSeekTolerance: Duration = NEAREST_SEEK_TOLERANCE

  override val stageableInterruptions: Set<Interruption> = setOf(Interruption.AppBackgrounded)
}

private fun stageSleep() {
  NSWorkspace.sharedWorkspace.notificationCenter.postNotificationName(
    aName = NSWorkspaceWillSleepNotification,
    `object` = null,
  )
}
