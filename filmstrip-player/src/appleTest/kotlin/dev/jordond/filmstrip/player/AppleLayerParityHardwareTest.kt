package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.player.contract.LayerParityContractTest
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.settle
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.bgraVideoOutput
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.coroutines.CoroutineScope
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemOutput
import platform.AVFoundation.AVPlayerItemVideoOutput
import platform.AVFoundation.addOutput
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.CoreMedia.CMTime
import platform.CoreVideo.CVPixelBufferRelease
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleLayerParityHardwareTest : LayerParityContractTest(AppleClipParity) {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `an exact seek into a layer shows the export frame`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit = layered(HALF)
      val held = outputSlotTime(outputSlotOf(INSIDE_LAYER, frameRate), frameRate)
      seekInto(scope, edit, held, SeekAccuracy.Exact) { landed, frame ->
        landed shouldBeNear held
        assertFramesSimilar(exportFrame(edit, landed), frame, message = "the layer frame after an exact seek")
        assertFramesDiffer(exportFrame(edit, BEFORE_LAYER), frame, message = "the exact seek drew no layer")
      }
    }

  @Test
  fun `a relaxed seek into a layer shows the export frame where it reports landing`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit = layered(HALF)
      val target = outputSlotTime(outputSlotOf(INSIDE_LAYER, frameRate), frameRate)
      seekInto(scope, edit, target, SeekAccuracy.Nearest) { landed, frame ->
        assertFramesSimilar(exportFrame(edit, landed), frame, message = "the frame a relaxed seek landed on at $landed")
      }
    }

  private suspend fun seekInto(
    scope: CoroutineScope,
    edit: Composition,
    target: Duration,
    accuracy: SeekAccuracy,
    check: suspend (Duration, TestFrame) -> Unit,
  ) {
    val engine = createEngine(scope) as AvPlayerEngine
    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the layered edit to become seekable") { recorder.lastState.hasComposition }
      val item = engine.platformPlayer.currentItem ?: fail("the player holds no item")
      val output = bgraVideoOutput()
      item.addOutput(output as AVPlayerItemOutput)
      val completed = recorder.seekCompletions.size
      engine.seekTo(target, accuracy)
      awaitContract("the seek to $target to complete") { recorder.seekCompletions.size > completed }

      val landed = recorder.seekCompletions[completed].position
      check(landed, output.awaitFrame(item, landed, "the frame the seek landed on"))
      settle()
    }
  }

  private infix fun Duration.shouldBeNear(expected: Duration) {
    if ((this - expected).absoluteValue >= FRAME_SLACK) fail("the seek landed at $this, not $expected")
  }

  private suspend fun AVPlayerItemVideoOutput.awaitFrame(
    item: AVPlayerItem,
    held: Duration,
    what: String,
  ): TestFrame {
    var frame: TestFrame? = null
    awaitContract("$what to reach the output") {
      val time = item.currentTime()
      if (hasNewPixelBufferForItemTime(time)) frame = heldFrameAt(time, held)
      frame != null
    }
    return frame ?: fail("no frame for $what")
  }

  private fun AVPlayerItemVideoOutput.heldFrameAt(
    time: CValue<CMTime>,
    held: Duration,
  ): TestFrame? =
    memScoped {
      val display = alloc<CMTime>()
      val buffer = copyPixelBufferForItemTime(time, itemTimeForDisplay = display.ptr) ?: return null
      try {
        val shown = display.readValue().toDuration()
        buffer.bgraToTestFrame().takeIf { (shown - held).absoluteValue < FRAME_SLACK }
      } finally {
        CVPixelBufferRelease(buffer)
      }
    }

  private companion object {
    val TIMEOUT = 5.minutes
    val FRAME_SLACK: Duration = 17.milliseconds
  }
}
