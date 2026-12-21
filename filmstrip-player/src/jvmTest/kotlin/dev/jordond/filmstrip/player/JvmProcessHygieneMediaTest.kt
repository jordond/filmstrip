package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class JvmProcessHygieneMediaTest {
  @Test
  fun `releasing the engine leaves no pump running`() =
    contractTest { scope ->
      val baseline = pumps()
      val subject = JvmEngineUnderTest(scope)
      var running: List<ProcessHandle> = emptyList()

      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to be ready") { recorder.lastState.hasComposition }
        subject.engine.play()
        awaitContract("a pump to be running") { (pumps() - baseline).isNotEmpty() }
        running = pumps() - baseline
      }

      running.shouldNotBeEmpty()

      running.filter { it.isAlive }.map { it.pid() } shouldBe emptyList()
    }

  @Test
  fun `a burst of seeks leaves one pump at a time`() =
    contractTest { scope ->
      val baseline = pumps()
      val subject = JvmEngineUnderTest(scope)

      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to be ready") { recorder.lastState.hasComposition }

        val before = recorder.seekCompletions.size
        PROBE_POSITIONS.forEach { subject.engine.seekTo(it, SeekAccuracy.Exact) }
        awaitContract("every seek to complete") { recorder.seekCompletions.size - before >= PROBE_POSITIONS.size }
        awaitStep("the engine to go quiet") { subject.engine.awaitQuiet() }

        awaitContract("the replaced pumps to exit") { (pumps() - baseline).size == 1 }
      }

      awaitStep("the released pump to finish") { subject.engine.awaitIdle() }
      awaitContract("the released pump to exit") { (pumps() - baseline).isEmpty() }
    }

  private fun pumps(): List<ProcessHandle> = runningPumps()
}
