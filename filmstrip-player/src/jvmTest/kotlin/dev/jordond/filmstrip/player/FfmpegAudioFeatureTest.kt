package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AudioOutput
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test

class FfmpegAudioFeatureTest {
  @Test
  fun `a machine with no sound device does not claim audio monitoring`() =
    contractTest { scope ->
      val planner = ScriptedPlanner { ScriptedStream(it, Long.MAX_VALUE, status = 0) }

      featuresOf(scope, planner, AudioOutput(opens = { false }, open = { FakeSink() })) shouldBe false
    }

  @Test
  fun `an engine with no audio output does not claim audio monitoring`() =
    contractTest { scope ->
      val planner = ScriptedPlanner { ScriptedStream(it, Long.MAX_VALUE, status = 0) }

      featuresOf(scope, planner, null) shouldBe false
    }

  @Test
  fun `a toolchain that cannot carry preview audio does not claim audio monitoring`() =
    contractTest { scope ->
      val planner = ScriptedPlanner(previewAudio = false) { ScriptedStream(it, Long.MAX_VALUE, status = 0) }

      featuresOf(scope, planner, AudioOutput(opens = { true }, open = { FakeSink() })) shouldBe false
    }

  @Test
  fun `a sound device and a toolchain that carries audio claim audio monitoring`() =
    contractTest { scope ->
      val planner = ScriptedPlanner { ScriptedStream(it, Long.MAX_VALUE, status = 0) }

      featuresOf(scope, planner, AudioOutput(opens = { true }, open = { FakeSink() })) shouldBe true
    }

  @Test
  fun `a refused line leaves the preview playing`() =
    contractTest { scope ->
      val planner = ScriptedPlanner { ScriptedStream(it, Long.MAX_VALUE, status = 0, audio = QueuedAudio(emptyList())) }
      val engine =
        FfmpegPlayerEngine(
          parent = scope,
          planner = planner,
          config = PlayerConfig(),
          audio = AudioOutput(opens = { true }, open = { null }),
        )

      withEngine(engine) { recorder ->
        engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        engine.setVolume(0.3f)
        engine.play()
        val before = engine.presentedAt
        awaitContract("frames to keep showing") { engine.presentedAt != before }
      }
    }

  private suspend fun featuresOf(
    scope: CoroutineScope,
    planner: ScriptedPlanner,
    audio: AudioOutput?,
  ): Boolean {
    val engine = FfmpegPlayerEngine(parent = scope, planner = planner, config = PlayerConfig(), audio = audio)
    var claimed = false
    withEngine(engine) {
      engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
      engine.setVolume(0.5f)
      claimed = engine.features.supports(PlayerFeature.AudioMonitoring)
    }
    return claimed
  }
}
