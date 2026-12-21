package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.chain.videoTrack
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.kenBurns
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_709_2
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_709_2
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private typealias Codes = Triple<Int, Int, Int>

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleStillDissolveHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a still dissolves into a clip by the shared mix`() =
    runTest(timeout = TIMEOUT) {
      val still = photo()
      val clip = MediaSource.ofPath(flatClip(PLAIN, "plain", FLAT_FRAMES))

      fun timeline(dissolved: Boolean): Composition =
        compositionOf {
          image(still, 1.seconds)
          clip(clip) {
            trim(Duration.ZERO, 1.seconds)
            if (dissolved) transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }

      withExport(timeline(dissolved = false), "still-to-clip-plain") { plain ->
        withExport(timeline(dissolved = true), "still-to-clip") { read ->
          val window = windowOf(timeline(dissolved = true), SPEC, clip = 1)
          read.frames shouldBe plain.frames - window.slots.count()
          val stillCodes = plain.at(5)
          val clipCodes = plain.at(40)
          assertSeparated(stillCodes, clipCodes)
          assertRamp(read, window, outgoing = { stillCodes }, incoming = { clipCodes })
        }
      }
    }

  @Test
  fun `a clip dissolves into a still by the shared mix`() =
    runTest(timeout = TIMEOUT) {
      val still = photo()
      val clip = MediaSource.ofPath(flatClip(PLAIN, "plain", FLAT_FRAMES))

      fun timeline(dissolved: Boolean): Composition =
        compositionOf {
          clip(clip) { trim(Duration.ZERO, 1.seconds) }
          image(still, 1.seconds) { if (dissolved) transitionIn(TransitionKind.Dissolve, WINDOW) }
        }

      withExport(timeline(dissolved = false), "clip-to-still-plain") { plain ->
        withExport(timeline(dissolved = true), "clip-to-still") { read ->
          val window = windowOf(timeline(dissolved = true), SPEC, clip = 1)
          read.frames shouldBe plain.frames - window.slots.count()
          val clipCodes = plain.at(5)
          val stillCodes = plain.at(40)
          assertSeparated(stillCodes, clipCodes)
          assertRamp(read, window, outgoing = { clipCodes }, incoming = { stillCodes })
        }
      }
    }

  @Test
  fun `a moving still dissolves into a clip by the shared mix`() =
    runTest(timeout = TIMEOUT) {
      val still =
        ImageSource.ofPath(
          rampPhotoFixture("filmstrip-still-dissolve-ramp", PHOTO_SIZE, RAMP_LEFT, RAMP_RIGHT),
        )
      val clip = MediaSource.ofPath(flatClip(PLAIN, "plain", FLAT_FRAMES))

      fun timeline(dissolved: Boolean): Composition =
        compositionOf {
          image(still, 1.seconds) { effects { kenBurns(NormalizedRect.Full, ZOOMED) } }
          clip(clip) {
            trim(Duration.ZERO, 1.seconds)
            if (dissolved) transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }

      withExport(timeline(dissolved = false), "moving-plain") { plain ->
        withExport(timeline(dissolved = true), "moving") { read ->
          val window = windowOf(timeline(dissolved = true), SPEC, clip = 1)
          val clipCodes = plain.at(40, PAN_X)
          assertSeparated(plain.at(5, PAN_X), clipCodes)
          val opening = plain.at(window.slots.first.toInt(), PAN_X)
          val closing = plain.at(window.slots.last.toInt(), PAN_X)
          withClue("the pan must move the still by more than twice the read tolerance: $opening against $closing") {
            (widest(opening, closing) > 2 * READ_TOLERANCE).shouldBeTrue()
          }
          window.slots.forEach { slot ->
            val progress = transitionProgressAt(slot, window.slots, window.easing)
            val expected = mixed(plain.at(slot.toInt(), PAN_X), clipCodes, progress)
            assertNear(read.at(slot.toInt(), PAN_X), expected, "slot $slot at progress $progress")
          }
        }
      }
    }

  @Test
  fun `a dissolve from a clip to a still on a tone mapped plan reads the shared mix`() =
    runTest(timeout = TIMEOUT) {
      val hdr = MediaSource.ofPath(hdrFixture(HdrTransfer.Pq))
      val still = photo()

      fun timeline(dissolved: Boolean): Composition =
        compositionOf {
          clip(hdr) { trim(Duration.ZERO, 500.milliseconds) }
          image(still, 500.milliseconds) { if (dissolved) transitionIn(TransitionKind.Dissolve, HDR_WINDOW) }
        }

      withExport(timeline(dissolved = false), "hdr-plain", MAPPED) { plain ->
        withExport(timeline(dissolved = true), "hdr", MAPPED) { read ->
          drawnByCompositor(timeline(dissolved = true), MAPPED) shouldBe true
          val window = windowOf(timeline(dissolved = true), MAPPED, clip = 1)
          val stillCodes = plain.at(plain.frames - 2)
          assertSeparated(plain.at(window.slots.first.toInt()), stillCodes)
          assertRamp(read, window, outgoing = { slot -> plain.at(slot) }, incoming = { stillCodes })
        }
      }
    }

  @Test
  fun `a last clip dissolved into from a still fades out over its own tail`() =
    runTest(timeout = TIMEOUT) {
      val still = photo()
      val clip = MediaSource.ofPath(flatClip(PLAIN, "long", LONG_FRAMES))

      fun timeline(edges: Boolean): Composition =
        compositionOf {
          image(still, 1.seconds)
          clip(clip) {
            trim(Duration.ZERO, 2.seconds)
            if (edges) {
              transitionIn(TransitionKind.Dissolve, WINDOW)
              transitionOut(TransitionKind.FadeThrough(COLOUR), TAIL)
            }
          }
        }

      withExport(timeline(edges = false), "last-plain") { plain ->
        withExport(timeline(edges = true), "last") { read ->
          val into = windowOf(timeline(edges = true), SPEC, clip = 1)
          val tail = windowOf(timeline(edges = true), SPEC, clip = 1, out = true)
          val stillCodes = plain.at(5)
          val clipCodes = plain.at(40)
          assertSeparated(stillCodes, clipCodes)
          assertRamp(read, into, outgoing = { stillCodes }, incoming = { clipCodes })
          assertSeparated(clipCodes, AUTHORED)
          assertRamp(read, tail, outgoing = { clipCodes }, incoming = { AUTHORED })
          assertNear(read.at(read.frames - 1), AUTHORED, "the last frame is the colour")
        }
      }
    }

  private suspend fun withExport(
    composition: Composition,
    name: String,
    spec: ExportSpec = SPEC,
    body: suspend (Read) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-still-dissolve-$name.mp4"
    filmstrip.exportOrFail(composition, spec, path)
    try {
      body(Read(path, videoSamplesOf(path).map { it.at }))
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private suspend fun resolvedOf(
    composition: Composition,
    spec: ExportSpec,
  ): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, spec)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun windowOf(
    composition: Composition,
    spec: ExportSpec,
    clip: Int,
    out: Boolean = false,
  ): ResolvedTransition {
    val laid = resolvedOf(composition, spec).videoTrack?.clips.orEmpty()[clip]
    return checkNotNull(if (out) laid.transitionOut else laid.transitionIn)
  }

  private suspend fun drawnByCompositor(
    composition: Composition,
    spec: ExportSpec,
  ): Boolean = resolvedOf(composition, spec).toAvComposition().drawnByCompositor

  private fun assertRamp(
    read: Read,
    window: ResolvedTransition,
    outgoing: (Int) -> Codes,
    incoming: (Int) -> Codes,
  ) {
    val slots = window.slots
    val count = (slots.last - slots.first + 1).toInt()
    listOf(count / 4 - 1, count / 2 - 1, count * 3 / 4 - 1).forEach { offset ->
      val slot = slots.first.toInt() + offset
      val progress = transitionProgressAt(slot.toLong(), slots, window.easing)
      assertNear(read.at(slot), mixed(outgoing(slot), incoming(slot), progress), "slot $slot at progress $progress")
    }
  }

  private fun mixed(
    from: Codes,
    to: Codes,
    progress: Double,
  ): Codes =
    Triple(
      dissolvedCode(from.first, to.first, progress),
      dissolvedCode(from.second, to.second, progress),
      dissolvedCode(from.third, to.third, progress),
    )

  private fun assertNear(
    read: Codes,
    expected: Codes,
    what: String,
  ) {
    withClue("$what read $read against $expected") {
      listOf(read.first - expected.first, read.second - expected.second, read.third - expected.third).forEach {
        (abs(it) <= READ_TOLERANCE).shouldBeTrue()
      }
    }
  }

  private fun assertSeparated(
    one: Codes,
    other: Codes,
  ) {
    withClue("a wrong weight of a tenth must miss by more than twice the read tolerance: $one against $other") {
      (widest(one, other) * WEIGHT_STEP > 2 * READ_TOLERANCE).shouldBeTrue()
    }
  }

  private fun widest(
    one: Codes,
    other: Codes,
  ): Int = maxOf(abs(one.first - other.first), abs(one.second - other.second), abs(one.third - other.third))

  private fun photo(): ImageSource = ImageSource.ofPath(photoFixture("filmstrip-still-dissolve", PHOTO_SIZE, STILL))

  private suspend fun flatClip(
    colour: Codes,
    name: String,
    frames: Int,
  ): String {
    val path = TestScratch.directory + "filmstrip-apple-still-dissolve-source-$name.mp4"
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
      withContext(Dispatchers.Default) {
        writeTaggedBars(
          path,
          frames,
          AVVideoColorPrimaries_ITU_R_709_2.orEmpty(),
          AVVideoYCbCrMatrix_ITU_R_709_2.orEmpty(),
          listOf(colour),
        )
      }
    }
    return path
  }

  private class Read(
    val path: String,
    private val times: List<Duration>,
  ) {
    val frames: Int get() = times.size

    fun at(
      slot: Int,
      x: Float = LEFT,
      y: Float = MIDDLE,
    ): Codes =
      frameOf(AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null), null, times[slot], inFileCodes = true)
        .average(x, y)
  }

  private companion object {
    const val RATE = 30
    const val FLAT_FRAMES = 36
    const val LONG_FRAMES = 66
    const val LEFT = 0.4375f
    const val MIDDLE = 0.5f
    const val PAN_X = 0.1f
    const val READ_TOLERANCE = 4
    const val WEIGHT_STEP = 0.1
    val PLAIN = Triple(30, 180, 90)
    val STILL = Triple(170, 120, 90)
    val RAMP_LEFT = Triple(0, 40, 240)
    val RAMP_RIGHT = Triple(240, 200, 0)
    val AUTHORED = Triple(200, 40, 160)
    val COLOUR = ArgbColor(0xFF000000L or (200L shl 16) or (40L shl 8) or 160L)
    val PHOTO_SIZE = Size(640, 360)
    val ZOOMED = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val WINDOW = 800.milliseconds
    val HDR_WINDOW = 400.milliseconds
    val TAIL = 800.milliseconds
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(FrameRate.of(RATE))
    val MAPPED = SPEC.withHdr(HdrMode.ToneMapToSdr)
  }
}
