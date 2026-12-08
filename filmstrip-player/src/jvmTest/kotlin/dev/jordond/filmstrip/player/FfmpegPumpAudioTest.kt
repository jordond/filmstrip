package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AudioOutput
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test

class FfmpegPumpAudioTest {
  @Test
  fun `the line starts once 1024 frames are buffered and playback is wanted`() =
    contractTest { scope ->
      val sink = FakeSink()
      val audio = QueuedAudio(listOf(ByteArray(FRAMES_1024 * FRAME_BYTES)), CompletableDeferred())

      played(scope, sink, audio) { _, _ ->
        awaitContract("the line to start") { sink.running }
        sink.bytes.size shouldBe FRAMES_1024 * FRAME_BYTES
      }
    }

  @Test
  fun `the line stays stopped under 1024 frames`() =
    contractTest { scope ->
      val sink = FakeSink()
      val audio = QueuedAudio(listOf(ByteArray(FRAMES_1024 * FRAME_BYTES - FRAME_BYTES)), CompletableDeferred())

      played(scope, sink, audio) { _, _ ->
        awaitContract("the audio to be written") { sink.bytes.size == FRAMES_1024 * FRAME_BYTES - FRAME_BYTES }
        awaitContract("a frame to show after it") { sink.flushes.isNotEmpty() }
        sink.running shouldBe false
        sink.starts shouldBe 0
      }
    }

  @Test
  fun `volume one writes the samples as read`() =
    contractTest { scope ->
      val sink = FakeSink()
      val block = padded(samples(1000, -2000, 32767, -32768))

      played(scope, sink, QueuedAudio(listOf(block), CompletableDeferred())) { _, _ ->
        awaitContract("the line to start") { sink.running }
        sink.bytes.contentEquals(block) shouldBe true
      }
    }

  @Test
  fun `volume one half halves the samples`() =
    contractTest { scope ->
      val sink = FakeSink()
      val block = padded(samples(1000, -2000, 32767, -32768))

      played(scope, sink, QueuedAudio(listOf(block), CompletableDeferred()), volume = 0.5f) { _, _ ->
        awaitContract("the line to start") { sink.running }
        sink.bytes.copyOf(8).contentEquals(samples(500, -1000, 16383, -16384)) shouldBe true
      }
    }

  @Test
  fun `volume zero writes silence`() =
    contractTest { scope ->
      val sink = FakeSink()
      val block = padded(samples(1000, -2000, 32767, -32768))

      played(scope, sink, QueuedAudio(listOf(block), CompletableDeferred()), volume = 0f) { _, _ ->
        awaitContract("the line to start") { sink.running }
        sink.bytes.all { it == 0.toByte() } shouldBe true
      }
    }

  @Test
  fun `a preview with no audio stream never starts the line`() =
    contractTest { scope ->
      val sink = FakeSink()
      val planner = ScriptedPlanner { ScriptedStream(it, Long.MAX_VALUE, status = 0) }

      withPlayback(scope, sink, planner) { engine, _ ->
        awaitContract("the audible open") { planner.audibleOpens > 0 }
        awaitContract("a frame to show") { engine.presentedAt != null }
        sink.starts shouldBe 0
        sink.bytes.size shouldBe 0
      }
    }

  @Test
  fun `pausing stops the line and playing again starts it`() =
    contractTest { scope ->
      val sink = FakeSink()
      val audio = QueuedAudio(listOf(ByteArray(FRAMES_1024 * FRAME_BYTES)), CompletableDeferred())

      played(scope, sink, audio) { engine, _ ->
        awaitContract("the line to start") { sink.running }
        engine.pause()
        awaitContract("the line to stop") { !sink.running }
        engine.play()
        awaitContract("the line to start again") { sink.running }
        sink.starts shouldBe 2
      }
    }

  @Test
  fun `a replaced pump flushes the line under a newer token`() =
    contractTest { scope ->
      val sink = FakeSink()
      val audio = QueuedAudio(listOf(ByteArray(FRAMES_1024 * FRAME_BYTES)), CompletableDeferred())

      played(scope, sink, audio) { engine, _ ->
        awaitContract("the line to start") { sink.running }
        val before = sink.flushes.size
        engine.seekTo(SEEK, dev.jordond.filmstrip.player.SeekAccuracy.Exact)
        awaitContract("the line to be flushed") { sink.flushes.size > before }
        sink.flushes.zipWithNext().all { (a, b) -> b >= a } shouldBe true
      }
    }

  private suspend fun played(
    scope: CoroutineScope,
    sink: FakeSink,
    audio: QueuedAudio,
    volume: Float = 1f,
    body: suspend (FfmpegPlayerEngine, dev.jordond.filmstrip.player.contract.ContractRecorder) -> Unit,
  ) {
    val planner = ScriptedPlanner { ScriptedStream(it, Long.MAX_VALUE, status = 0, audio = audio) }
    withPlayback(scope, sink, planner, volume, body)
  }

  private suspend fun withPlayback(
    scope: CoroutineScope,
    sink: FakeSink,
    planner: ScriptedPlanner,
    volume: Float = 1f,
    body: suspend (FfmpegPlayerEngine, dev.jordond.filmstrip.player.contract.ContractRecorder) -> Unit,
  ) {
    val engine =
      FfmpegPlayerEngine(
        parent = scope,
        planner = planner,
        config = PlayerConfig(),
        audio = AudioOutput(opens = { true }, open = { sink }),
      )
    withEngine(engine) { recorder ->
      engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the first frame to land") { recorder.playhead != null }
      engine.setVolume(volume)
      engine.play()
      body(engine, recorder)
    }
  }

  private fun padded(head: ByteArray): ByteArray = head + ByteArray(FRAMES_1024 * FRAME_BYTES - head.size)

  private companion object {
    const val FRAMES_1024 = 1024

    const val FRAME_BYTES = 4

    val SEEK = kotlin.time.Duration.parse("1s")
  }
}
