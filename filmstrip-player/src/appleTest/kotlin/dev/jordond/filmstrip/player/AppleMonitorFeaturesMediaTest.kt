package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.TestResult
import platform.AVFoundation.volume
import kotlin.test.Test

@OptIn(ExperimentalForeignApi::class)
class AppleMonitorFeaturesMediaTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `the engine reports audio monitoring`(): TestResult =
    contractTest { scope ->
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine

      withEngine(engine) { engine.features.supports(PlayerFeature.AudioMonitoring) shouldBe true }
    }

  @Test
  fun `a volume reaches the platform player clamped to zero and one`(): TestResult =
    contractTest { scope ->
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine

      withEngine(engine) {
        engine.setVolume(VOLUME)
        engine.platformPlayer.volume shouldBe VOLUME
        engine.setVolume(TOO_LOUD)
        engine.platformPlayer.volume shouldBe 1f
        engine.setVolume(NEGATIVE)
        engine.platformPlayer.volume shouldBe 0f
      }
    }

  private companion object {
    const val VOLUME = 0.4f
    const val TOO_LOUD = 1.5f
    const val NEGATIVE = -1f
  }
}
