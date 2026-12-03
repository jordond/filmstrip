package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerConfig
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestResult

/**
 * What a released engine and a closed player answer, run by [PlayerEngineContractTest] on every backend.
 *
 * Nothing may wait on either. A load asked of a released engine is answered at once with
 * [SetCompositionResult.Superseded], and a closed player reads [PlaybackStatus.Released] the moment `close()` returns.
 *
 * @param createEngine Builds a fresh engine holding no composition.
 * @param fixture A composition the backend can load.
 * @param frameRate The output frame rate [fixture] plays at.
 */
internal class ReleaseContract(
  private val createEngine: (CoroutineScope) -> EngineUnderTest,
  private val fixture: Composition,
  private val frameRate: FrameRate,
) {
  /**
   * Loads, disposes, then asks for an equal and a new composition, and checks each is answered once with
   * [SetCompositionResult.Superseded].
   */
  fun aReleasedEngineSupersedesEveryLoad(): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) {
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        subject.engine.dispose()
        val answers = mutableListOf<SetCompositionResult>()

        subject.engine.setComposition(SetCompositionRequest(fixture)) { answers += it }
        subject.engine.setComposition(SetCompositionRequest(fixture.cutInTwo(frameRate))) { answers += it }

        awaitContract("both loads to be answered") { answers.size >= 2 }
        settle()
        answers shouldBe listOf(SetCompositionResult.Superseded, SetCompositionResult.Superseded)
      }
    }

  /**
   * Loads through a player, closes it, and checks it reads released at once, tells a state listener once, answers a
   * load with [SetCompositionResult.Superseded] and ignores the transport.
   */
  fun aClosedPlayerIsReleasedAndAnswers(): TestResult =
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
        val statuses = mutableListOf<PlaybackStatus>()
        val events = mutableListOf<PlaybackEvent>()
        player.addStateListener { statuses += it.status }
        player.addEventListener { events += it }
        awaitContract("the player to load") { player.state.value.hasComposition }
        events.clear()

        player.close()

        player.state.value.status shouldBe PlaybackStatus.Released
        awaitContract("a state listener to hear the release") { PlaybackStatus.Released in statuses }
        awaitStep("a closed player to answer a load") {
          player.setComposition(fixture, startAt = null, playWhenReady = true)
        } shouldBe SetCompositionResult.Superseded
        player.play()
        player.seekTo(player.currentPosition(), SeekAccuracy.Exact)
        player.close()
        settle()
        statuses.count { it == PlaybackStatus.Released } shouldBe 1
        player.state.value.status shouldBe PlaybackStatus.Released
        events.shouldBeEmpty()
      }
    }
}
