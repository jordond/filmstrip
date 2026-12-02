package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.player.PlayerConfig
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.withContext

/**
 * What a player does with commands from a thread that is not its engine's, run by [PlayerEngineContractTest] on
 * every backend.
 *
 * The browser has one thread, so there the case runs on it.
 *
 * @param createEngine Builds a fresh engine holding no composition.
 * @param fixture A composition the backend can load.
 */
internal class CallerThreadContract(
  private val createEngine: (CoroutineScope) -> EngineUnderTest,
  private val fixture: Composition,
) {
  /**
   * Loads through a player, then plays and pauses from another thread, and checks the player ends paused.
   */
  fun aPlayThenPauseFromAnotherThreadEndsPaused(): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) {
        val player =
          Filmstrip {
            autoRegister(false).addPlayerEngineFactory {
              _,
              _,
              ->
              subject.engine
            }
          }.preview(fixture, PlayerConfig())
        awaitContract("the player to load") { player.state.value.hasComposition }

        withContext(Dispatchers.Default) {
          player.play()
          player.pause()
        }
        settle()

        player.state.value.playWhenReady shouldBe false
        player.close()
      }
    }
}
