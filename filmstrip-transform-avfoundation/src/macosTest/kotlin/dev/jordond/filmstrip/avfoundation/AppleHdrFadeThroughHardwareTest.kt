package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.signalFromTenBitCodes
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleHdrFadeThroughHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a PQ clip fades in from a colour and out to it in display light`() =
    runTest(timeout = TIMEOUT) { assertFadesInLight(HdrTransfer.Pq) }

  @Test
  fun `an HLG clip fades in from a colour and out to it in display light`() =
    runTest(timeout = TIMEOUT) { assertFadesInLight(HdrTransfer.Hlg) }

  private suspend fun assertFadesInLight(transfer: HdrTransfer) {
    val source = MediaSource.ofPath(hdrFixture(transfer))
    val colour = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(COLOUR)))

    fun timeline(faded: Boolean): Composition =
      compositionOf {
        clip(source) {
          effects { crop(AspectRatio.Square, Fit.Contain) }
          if (faded) {
            transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
            transitionOut(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
          }
        }
        fill(Fill.Solid(FILL))
      }

    withExport(timeline(faded = false), "$transfer-plain") { plain ->
      withExport(timeline(faded = true), "$transfer-faded") { read ->
        read.frames shouldBe plain.frames
        val bar = plain.at(PURE, BAR)
        assertSeparated(transfer, bar, colour)

        listOf(PICTURE, BAR).forEach { point ->
          assertNear(read.at(PURE, point), plain.at(PURE, point), "$transfer slot $PURE at $point is the clip")
          listOf(INTO.first + MIDDLE_OFFSET, INTO.first + INTERIOR_OFFSET).forEach { slot ->
            val progress = transitionProgressAt(slot.toLong(), INTO.toLongRange(), Easing.Linear)
            val expected = dissolvedHdrCodes(colour, plain.at(slot, point), progress, transfer)
            assertNear(read.at(slot, point), expected, "$transfer slot $slot at $point fading in at $progress")
          }
          listOf(OUT.first + MIDDLE_OFFSET, OUT.first + INTERIOR_OFFSET).forEach { slot ->
            val progress = transitionProgressAt(slot.toLong(), OUT.toLongRange(), Easing.Linear)
            val expected = dissolvedHdrCodes(plain.at(slot, point), colour, progress, transfer)
            assertNear(read.at(slot, point), expected, "$transfer slot $slot at $point fading out at $progress")
          }
          assertNear(read.at(OUT.last, point), colour, "$transfer last slot at $point is the colour")
        }
      }
    }
  }

  private fun assertSeparated(
    transfer: HdrTransfer,
    bar: IntArray,
    colour: IntArray,
  ) {
    listOf(MIDDLE_OFFSET, INTERIOR_OFFSET).forEach { offset ->
      val progress = transitionProgressAt((OUT.first + offset).toLong(), OUT.toLongRange(), Easing.Linear)
      val light = dissolvedHdrCodes(bar, colour, progress, transfer)
      val signal = IntArray(3) { dissolvedCode(bar[it], colour[it], progress) }
      assertApart(light, signal, "a mix of signal codes at $progress on $transfer")
      if (transfer == HdrTransfer.Hlg) {
        assertApart(light, workingSpaceMix(bar, colour, progress), "a mix in Core Image's light at $progress")
      }
    }
  }

  private fun workingSpaceMix(
    from: IntArray,
    to: IntArray,
    progress: Double,
  ): IntArray {
    val earlier = nitsOfHlgCodes(signalFromTenBitCodes(from[0], from[1], from[2]).toList())
    val later = nitsOfHlgCodes(signalFromTenBitCodes(to[0], to[1], to[2]).toList())
    val mixed = List(3) { (earlier[it] + (later[it] - earlier[it]) * progress).toFloat() }
    return tenBitCodesFromSignal(hlgCodesOfNits(mixed).toFloatArray())
  }

  private fun assertApart(
    light: IntArray,
    other: IntArray,
    what: String,
  ) {
    withClue("$what lands on ${other.toList()}, too near the light mix ${light.toList()} to tell apart") {
      val widest = light.indices.maxOf { abs(light[it] - other[it]) }
      (widest > 2 * HDR_CODE_TOLERANCE).shouldBeTrue()
    }
  }

  private fun assertNear(
    read: IntArray,
    expected: IntArray,
    what: String,
  ) {
    withClue("$what read ${read.toList()} against ${expected.toList()}") {
      read.indices.all { abs(read[it] - expected[it]) <= HDR_CODE_TOLERANCE }.shouldBeTrue()
    }
  }

  private suspend fun withExport(
    composition: Composition,
    name: String,
    body: suspend (Read) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-hdr-fade-$name.mp4"
    filmstrip.exportOrFail(composition, SPEC, path)
    try {
      body(Read(path, videoSamplesOf(path).map { it.at }))
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private class Read(
    private val path: String,
    private val times: List<Duration>,
  ) {
    val frames: Int get() = times.size

    fun at(
      slot: Int,
      point: Pair<Float, Float>,
    ): IntArray {
      val frame = hdrFrameOf(path, times[slot]) ?: error("could not decode slot $slot of $path")
      return frame.codesAt(point.first, point.second).toIntArray()
    }
  }

  private companion object {
    const val RATE = 30
    const val HDR_CODE_TOLERANCE = 4
    const val PURE = 30
    const val MIDDLE_OFFSET = 5
    const val INTERIOR_OFFSET = 8
    val INTO = 0..11
    val OUT = 48..59
    val PICTURE = 0.5f to 0.5f
    val BAR = 0.5f to 0.1f
    val FILL = ArgbColor(0xFF808080L)
    val COLOUR = ArgbColor(0xFF0000FFL)
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        hdr = HdrMode.KeepHdr,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(FrameRate.of(RATE))

    fun IntRange.toLongRange(): LongRange = first.toLong()..last.toLong()
  }
}
