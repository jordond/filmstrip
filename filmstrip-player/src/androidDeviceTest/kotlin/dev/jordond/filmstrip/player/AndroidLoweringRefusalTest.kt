package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class AndroidLoweringRefusalTest {
  @Test
  fun aLoweringRefusalReadsAsTheErrorItCarries() =
    contractTest { scope ->
      val engine =
        Media3PlayerEngine(
          parent = scope,
          context = contractContext(),
          planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
          config = PlayerConfig(),
          lower = { _, _ -> throw Media3LoweringFailure(FilmstripError.SourceUnreadable("clip.mp4", REASON)) },
          keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
        )
      withEngine(engine) { recorder ->
        val failed =
          engine
            .awaitComposition(androidFixtureComposition())
            .shouldBeInstanceOf<SetCompositionResult.Failure>()

        failed.error shouldBe PlaybackError.SourceUnreadable(REASON)
        recorder.lastState.status shouldBe PlaybackStatus.Error(failed.error)
      }
    }

  private companion object {
    const val REASON = "Nothing in this composition contributes a track to encode."
  }
}
