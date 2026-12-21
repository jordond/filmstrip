package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import dev.jordond.filmstrip.player.internal.KEY_WARM_REACH
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class FfmpegKeyWarmTest {
  @Test
  fun `a structural load warms the keys around the playhead only`() =
    contractTest { scope ->
      val planner = ScriptedPlanner(holdKeyReads = true) { ScriptedStream(it, Long.MAX_VALUE, status = 0) }
      val engine = FfmpegPlayerEngine(parent = scope, planner = planner, config = PlayerConfig(), audio = null)

      withEngine(engine) {
        engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the keys to be warmed") { planner.keyReads.size == 1 }

        val ask = planner.keyReads.single()
        (ask.to - ask.from) shouldBeLessThanOrEqualTo KEY_WARM_REACH * 2
      }
    }

  @Test
  fun `a newer load cancels the warm read of the one before`() =
    contractTest { scope ->
      val planner = ScriptedPlanner(holdKeyReads = true) { ScriptedStream(it, Long.MAX_VALUE, status = 0) }
      val engine = FfmpegPlayerEngine(parent = scope, planner = planner, config = PlayerConfig(), audio = null)

      withEngine(engine) {
        engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first warm read") { planner.keyReads.size == 1 }

        engine.awaitComposition(jvmTwoClipComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()

        awaitContract("the first read to be cancelled") { planner.cancelledKeyReads == 1 }
        awaitContract("the second warm read") { planner.keyReads.size == 2 }
      }
    }
}
