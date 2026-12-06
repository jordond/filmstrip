package dev.jordond.filmstrip.player

import android.content.Intent
import android.media.AudioManager
import dev.jordond.filmstrip.player.contract.EngineUnderTest
import dev.jordond.filmstrip.player.contract.Interruption
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.platformDuration
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration

internal class AndroidEngineUnderTest(
  scope: CoroutineScope,
  planner: Media3PreviewPlanner = Media3PreviewPlanner(CONTRACT_COMPONENTS),
) : EngineUnderTest {
  override val engine: Media3PlayerEngine =
    forcePreviewRouteFromArguments().let {
      Media3PlayerEngine(
        parent = scope,
        context = contractContext(),
        planner = planner,
        config = PlayerConfig(),
      )
    }

  override val platformLoads: Int get() = engine.platformLoads

  override val platformDuration: Duration? get() = engine.platformDuration

  override val reportsPlatformDuration: Boolean = true

  override val pauseLandsOnSlot: Boolean get() = true

  override suspend fun awaitQuiet() {
    engine.fence.awaitDrained()
  }

  override fun stage(interruption: Interruption) {
    when (interruption) {
      Interruption.OutputRouteChanged -> {
        engine.interruptions.receiver.onReceive(
          contractContext(),
          Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
        )
      }
      else -> {
        throw NotImplementedError("Android raises nothing for $interruption.")
      }
    }
  }
}
