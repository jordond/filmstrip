package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent
import dev.jordond.filmstrip.ffmpeg.ffmpegBackend
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AudioOutput
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import dev.jordond.filmstrip.player.internal.JAVA_SOUND_NO_LINE
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class FfmpegAudioLineTest {
  private val events = CopyOnWriteArrayList<DiagnosticEvent>()

  private val components =
    Filmstrip {
      ffmpegBackend()
      addDiagnosticListener { events += it }
    }.components()

  @Test
  fun `a replaced pump drops what it wrote and the new one writes its own audio`() =
    contractTest { scope ->
      val sink = FakeSink()
      var opens = 0
      val planner =
        ScriptedPlanner(components) {
          val tag = (++opens).toByte()
          val block = ByteArray(FRAMES_1024 * FRAME_BYTES) { tag }
          ScriptedStream(it, Long.MAX_VALUE, status = 0, audio = QueuedAudio(listOf(block), CompletableDeferred()))
        }

      withPlayback(scope, planner, sink) { engine ->
        awaitContract("the first audio") { sink.bytes.isNotEmpty() }
        val first = sink.bytes.first()
        val before = sink.flushes.size
        engine.seekTo(1.seconds, SeekAccuracy.Exact)
        awaitContract("the second pump's audio") { sink.bytes.isNotEmpty() && sink.bytes.all { it != first } }

        (sink.flushes.size > before) shouldBe true
        sink.flushes.zipWithNext().all { (a, b) -> b > a } shouldBe true
      }
    }

  @Test
  fun `a feed that ends early hands the clock over and the frames keep showing`() =
    contractTest { scope ->
      val sink = FakeSink()
      val audio = QueuedAudio(listOf(ByteArray(FRAMES_1024 * FRAME_BYTES)))
      val planner = ScriptedPlanner(components) { ScriptedStream(it, Long.MAX_VALUE, status = 0, audio = audio) }

      withPlayback(scope, planner, sink) { engine ->
        awaitContract("the line to start") { sink.starts > 0 }
        awaitContract("frames past the end of the audio") { engine.presentedAt?.let { it > 1.seconds } == true }
        events.none { it.name == JAVA_SOUND_NO_LINE } shouldBe true
      }
    }

  @Test
  fun `a line that stops moving reports once and the picture carries on`() =
    contractTest { scope ->
      val sink = FakeSink()
      val audio = QueuedAudio(listOf(ByteArray(FRAMES_1024 * FRAME_BYTES)), CompletableDeferred())
      val planner = ScriptedPlanner(components) { ScriptedStream(it, Long.MAX_VALUE, status = 0, audio = audio) }

      withPlayback(scope, planner, sink) { engine ->
        awaitContract("the line to start") { sink.starts > 0 }
        awaitContract(
          "the picture to pass where the line stopped",
        ) { engine.presentedAt?.let { it > 1.seconds } == true }

        events.filter { it.name == JAVA_SOUND_NO_LINE }.size shouldBe 1
      }
    }

  @Test
  fun `a second engine refused a line reports it and leaves the first playing`() =
    contractTest { scope ->
      val sink = FakeSink()
      val audio = QueuedAudio(listOf(ByteArray(FRAMES_1024 * FRAME_BYTES)), CompletableDeferred())
      val first = ScriptedPlanner(components) { ScriptedStream(it, Long.MAX_VALUE, status = 0, audio = audio) }
      val second = ScriptedPlanner(components) { ScriptedStream(it, Long.MAX_VALUE, status = 0) }

      withPlayback(scope, first, sink) { _ ->
        awaitContract("the first line to start") { sink.running }
        val refused = FfmpegPlayerEngine(scope, second, PlayerConfig(), AudioOutput(opens = { true }, open = { null }))
        withEngine(refused) { recorder ->
          refused.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
          awaitContract("the first frame to land") { recorder.playhead != null }
          refused.play()
          awaitContract("the refusal to be reported") { events.any { it.name == JAVA_SOUND_NO_LINE } }
        }

        sink.running shouldBe true
        sink.closed shouldBe false
      }
    }

  private suspend fun withPlayback(
    scope: kotlinx.coroutines.CoroutineScope,
    planner: ScriptedPlanner,
    sink: FakeSink,
    body: suspend (FfmpegPlayerEngine) -> Unit,
  ) {
    val engine =
      FfmpegPlayerEngine(scope, planner, PlayerConfig(), AudioOutput(opens = { true }, open = { sink }))
    withEngine(engine) { recorder ->
      engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the first frame to land") { recorder.playhead != null }
      engine.play()
      body(engine)
    }
  }

  private companion object {
    const val FRAMES_1024 = 1024

    const val FRAME_BYTES = 4
  }
}
