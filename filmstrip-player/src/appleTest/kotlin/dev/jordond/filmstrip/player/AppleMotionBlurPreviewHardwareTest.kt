package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.filters.FilterEffectResolver
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.player.contract.ContractRecorder
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.settle
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.AvPreviewPlanner
import dev.jordond.filmstrip.player.internal.bgraVideoOutput
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.compareFrames
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemOutput
import platform.AVFoundation.AVPlayerItemVideoOutput
import platform.AVFoundation.addOutput
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGRectMake
import platform.CoreMedia.CMTime
import platform.CoreVideo.CVPixelBufferRelease
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class, ExperimentalFilmstripApi::class)
class AppleMotionBlurPreviewHardwareTest {
  private val components =
    ComponentRegistry
      .Builder()
      .addEffectResolver(BuiltInEffectResolver())
      .addEffectResolver(FilterEffectResolver())
      .build()

  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a paused seek shows the blurred frame`() = assertPreviewBlurs(seeks = listOf(20, 31, 6)) { vhs -> plain(vhs) }

  @Test
  fun `a paused seek into a slowed clip shows the blurred frame`() =
    assertPreviewBlurs(seeks = listOf(21, 40, 9)) { vhs ->
      val source = moving(PAN)
      compositionOf {
        clip(source) { speed(0.5) }
        effects(listOf(vhs))
      }
    }

  @Test
  fun `a paused seek into a dissolve shows both clips blurred`() =
    assertPreviewBlurs(seeks = listOf(20, 23, 17)) { vhs -> dissolve(vhs) }

  @Test
  fun `a pause after playing holds the blurred frame`() =
    assertPreviewBlurs(seeks = listOf(3), plays = true) { vhs -> plain(vhs) }

  @Test
  fun `a pause after playing a slowed clip holds the blurred frame`() =
    assertPreviewBlurs(seeks = listOf(3), plays = true) { vhs ->
      val source = moving(PAN)
      compositionOf {
        clip(source) { speed(0.5) }
        effects(listOf(vhs))
      }
    }

  @Test
  fun `a pause after playing inside a dissolve holds both clips blurred`() =
    assertPreviewBlurs(seeks = listOf(11), plays = true) { vhs -> dissolve(vhs) }

  private suspend fun plain(vhs: Vhs): Composition {
    val source = moving(PAN)
    return compositionOf {
      clip(source)
      effects(listOf(vhs))
    }
  }

  private suspend fun dissolve(vhs: Vhs): Composition {
    val from = moving(PAN)
    val to = moving(BACK)
    return compositionOf {
      clip(from) { trim(Duration.ZERO, 900.milliseconds) }
      clip(to) {
        trim(Duration.ZERO, 900.milliseconds)
        transitionIn(TransitionKind.Dissolve, 400.milliseconds)
      }
      effects(listOf(vhs))
    }
  }

  private fun assertPreviewBlurs(
    seeks: List<Int>,
    plays: Boolean = false,
    editOf: suspend (Vhs) -> Composition,
  ) = contractTest(timeout = TIMEOUT) { scope ->
    val edit = editOf(Vhs())
    val sharp = editOf(Vhs(motionBlur = 0f))
    val engine =
      AvPlayerEngine(
        scope,
        AvPreviewPlanner(components),
        PlayerConfig(),
        muted = true,
        keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
      )
    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
      val item = engine.platformPlayer.currentItem ?: fail("the player holds no item")
      val output = bgraVideoOutput()
      item.addOutput(output as AVPlayerItemOutput)
      seeks.forEach { slot ->
        val at = outputSlotTime(slot.toLong(), RATE)
        val sought = engine.seekAndRead(recorder, item, output, at)
        assertBlurred(sought, edit, sharp, at)
        if (plays) {
          engine.play()
          awaitContract("the preview to play past $at") { item.currentTime().toDuration() > at + PLAYED }
          engine.pause()
          settle()
          val (shown, frame) = output.frameAt(item.currentTime()) ?: fail("the pause held no frame")
          withClue("paused at $shown after $at") { (shown - at) shouldBeGreaterThan PLAYED / 2 }
          assertBlurred(frame, edit, sharp, shown)
        }
      }
      settle()
    }
  }

  private suspend fun assertBlurred(
    frame: TestFrame,
    edit: Composition,
    sharp: Composition,
    at: Duration,
  ) {
    val blurred = compareFrames(appleExportFrame(edit, at, components), frame).meanAbsoluteDifference
    val unblurred = compareFrames(appleExportFrame(sharp, at, components), frame).meanAbsoluteDifference
    withClue("the frame at $at against the blurred export") { blurred shouldBeLessThan NEAR_CODES }
    withClue("the frame at $at against the sharp export") { unblurred shouldBeGreaterThan FAR_CODES }
  }

  private suspend fun AvPlayerEngine.seekAndRead(
    recorder: ContractRecorder,
    item: AVPlayerItem,
    output: AVPlayerItemVideoOutput,
    at: Duration,
  ): TestFrame {
    val completed = recorder.seekCompletions.size
    seekTo(at, SeekAccuracy.Exact)
    awaitContract("the seek to $at to complete") { recorder.seekCompletions.size > completed }
    var frame: TestFrame? = null
    awaitContract("the frame at $at to reach the output") {
      frame =
        output
          .frameAt(item.currentTime())
          ?.takeIf { (shown) -> (shown - at).absoluteValue < FRAME_SLACK }
          ?.second
      frame != null
    }
    return frame ?: fail("no frame at $at")
  }

  private fun AVPlayerItemVideoOutput.frameAt(time: CValue<CMTime>): Pair<Duration, TestFrame>? =
    memScoped {
      val display = alloc<CMTime>()
      val buffer = copyPixelBufferForItemTime(time, itemTimeForDisplay = display.ptr) ?: return null
      try {
        display.readValue().toDuration() to buffer.bgraToTestFrame()
      } finally {
        CVPixelBufferRelease(buffer)
      }
    }

  private suspend fun moving(pan: KenBurns): MediaSource = AppleClipParity.exportedSource(panned(pan))

  private fun panned(pan: KenBurns): Composition =
    Composition(
      listOf(Track(listOf(Clip(MediaSource.Image(ImageSource.ofPath(texture()), RUN), effects = listOf(pan))))),
    )

  private fun texture(): String =
    photoWritten("filmstrip-player-texture.png", TEXTURE) { context ->
      val random = Random(TEXTURE_SEED)
      CELLS_PX.forEach { cell ->
        for (top in 0 until TEXTURE.height step cell) {
          for (left in 0 until TEXTURE.width step cell) {
            CGContextSetRGBFillColor(
              c = context,
              red = random.nextDouble(),
              green = random.nextDouble(),
              blue = random.nextDouble(),
              alpha = CELL_ALPHA,
            )
            CGContextFillRect(
              context,
              CGRectMake(left.toDouble(), top.toDouble(), cell.toDouble(), cell.toDouble()),
            )
          }
        }
      }
    }

  private companion object {
    val TIMEOUT = 5.minutes
    val RATE = FrameRate.of(FIXTURE_FRAME_RATE)
    val RUN = 1500.milliseconds
    val PLAYED = 200.milliseconds
    val FRAME_SLACK = 5.milliseconds
    val TEXTURE = Size(1280, 720)
    val CELLS_PX = listOf(80, 16)
    val PAN =
      KenBurns(
        from = NormalizedRect(0f, 0.25f, 0.5f, 0.75f),
        to = NormalizedRect(0.5f, 0.25f, 1f, 0.75f),
        easing = Easing.Linear,
      )
    val BACK = KenBurns(from = PAN.to, to = PAN.from, easing = Easing.Linear)
    const val TEXTURE_SEED = 7
    const val CELL_ALPHA = 0.5
    const val NEAR_CODES = 0.1
    const val FAR_CODES = 1.0
  }
}
