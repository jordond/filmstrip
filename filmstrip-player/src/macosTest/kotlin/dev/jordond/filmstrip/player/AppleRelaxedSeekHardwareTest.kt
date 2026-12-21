package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.avfoundation.internal.interop.AvSyncReader
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.NEAREST_SEEK_TOLERANCE
import dev.jordond.filmstrip.player.internal.bgraVideoOutput
import dev.jordond.filmstrip.player.internal.frameRate
import dev.jordond.filmstrip.player.internal.nearestSeekLanding
import dev.jordond.filmstrip.test.TestFrame
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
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
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleRelaxedSeekHardwareTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a relaxed seek reports the slot of the frame it shows`() =
    reportsTheSlotOfTheFrameItShows(Shape(build = { longEdit() }, positions = KEY_POSITIONS, snaps = true))

  @Test
  fun `a relaxed seek away from every key reports the slot of the frame it shows`() =
    reportsTheSlotOfTheFrameItShows(Shape(build = { longEdit() }, positions = OFF_KEY_POSITIONS, snaps = false))

  @Test
  fun `a relaxed seek across a slower source behind an opening clip reports the slot of the frame it shows`() =
    reportsTheSlotOfTheFrameItShows(Shape(build = { slowerBehindAnOpening() }, positions = SLOWER_POSITIONS))

  @Test
  fun `a relaxed seek at an NTSC rate reports the slot of the frame it shows`() =
    reportsTheSlotOfTheFrameItShows(Shape(build = { ntscEdit() }, positions = KEY_POSITIONS + OFF_KEY_POSITIONS))

  @Test
  fun `a relaxed seek in a clip at speed two reports the slot of the frame it shows`() =
    reportsTheSlotOfTheFrameItShows(Shape(build = { longEdit(speed = 2.0) }, positions = FAST_POSITIONS))

  private class Shape(
    val build: suspend () -> Composition,
    val positions: List<Duration>,
    val snaps: Boolean? = null,
  )

  private fun reportsTheSlotOfTheFrameItShows(shape: Shape) =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit = shape.build()
      val resolved = appleExportLowering(edit)
      val keys = AvSyncReader(AppleScratch.defaultRoot)
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine
      withEngine(engine) { recorder ->
        engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val item = engine.platformPlayer.currentItem ?: fail("the player holds no item")
        val output = bgraVideoOutput()
        item.addOutput(output as AVPlayerItemOutput)

        for (at in shape.positions) {
          val before = recorder.seekCompletions.size
          engine.seekTo(at, SeekAccuracy.Nearest)
          awaitContract("the relaxed seek to $at to complete") { recorder.seekCompletions.size > before }
          engine.drainCallbacks()

          val landing =
            resolved.nearestSeekLanding(
              at,
              LOGIC_KEY_READ_DEADLINE,
            ) { source, ask -> keys.read(source, ask) }
          val reported = recorder.seekCompletions.last().position
          val time = item.currentTime()
          awaitContract("a pixel buffer after the seek to $at") { output.hasNewPixelBufferForItemTime(time) }
          val (displayed, shown) = output.displayedAt(time, at)

          withClue("the relaxed seek to $at, shown at $displayed, landing ${landing.time}") {
            shape.snaps?.let { landing.onKey shouldBe it }
            reported shouldBe landing.time
            (displayed - reported).absoluteValue shouldBeLessThanOrEqualTo TICK_SLACK
            (reported - at).absoluteValue shouldBeLessThanOrEqualTo
              NEAREST_SEEK_TOLERANCE + outputSlotTime(1, resolved.frameRate)
            shown.pixels.contentEquals(appleExportFrame(edit, reported).pixels) shouldBe true
          }
          recorder.playhead shouldBe reported
        }
        keys.close()
      }
    }

  private fun AVPlayerItemVideoOutput.displayedAt(
    time: CValue<CMTime>,
    at: Duration,
  ): Pair<Duration, TestFrame> =
    memScoped {
      val display = alloc<CMTime>()
      val buffer = copyPixelBufferForItemTime(time, itemTimeForDisplay = display.ptr) ?: fail("no buffer after $at")
      try {
        display.readValue().toDuration() to buffer.bgraToTestFrame()
      } finally {
        CVPixelBufferRelease(buffer)
      }
    }

  private suspend fun slowerBehindAnOpening(): Composition =
    Composition(
      tracks =
        listOf(
          Track(
            listOf(
              Clip(MediaSource.ofPath(appleFixture(LONG)), TimeRange.of(Duration.ZERO, LEAD)),
              Clip(AppleShortClips.sourceAt(FrameRate.of(SLOWER_RATE))),
            ),
          ),
        ),
    )

  private suspend fun ntscEdit(): Composition {
    val path = AppleClipParity.export(longEdit(), ExportSpec(frameRate = FrameRate.ntsc(NTSC_BASE)))
    return Composition(tracks = listOf(Track(listOf(Clip(MediaSource.ofPath(path))))))
  }

  private fun longEdit(speed: Double = 1.0): Composition =
    Composition(
      tracks =
        listOf(
          Track(
            listOf(
              Clip(
                MediaSource.ofPath(appleFixture(LONG)),
                TimeRange.of(Duration.ZERO, LONG_LENGTH),
                speed = ClipSpeed.Constant(speed),
              ),
            ),
          ),
        ),
    )

  private companion object {
    const val LONG = "apple_export_long.mp4"
    val LONG_LENGTH: Duration = 5.seconds
    val TIMEOUT: Duration = 3.minutes
    const val SLOWER_RATE = 24
    val TICK_SLACK: Duration = 1.milliseconds
    val LEAD: Duration = 500.milliseconds
    val SLOWER_POSITIONS: List<Duration> =
      listOf(560.milliseconds, 1060.milliseconds, 1480.milliseconds, 1790.milliseconds)

    const val NTSC_BASE = 30
    val KEY_POSITIONS: List<Duration> = listOf(4011.milliseconds, 1111.milliseconds, 3811.milliseconds)
    val OFF_KEY_POSITIONS: List<Duration> = listOf(2411.milliseconds, 1451.milliseconds)
    val FAST_POSITIONS: List<Duration> = listOf(2011.milliseconds, 561.milliseconds, 1301.milliseconds)
  }
}
