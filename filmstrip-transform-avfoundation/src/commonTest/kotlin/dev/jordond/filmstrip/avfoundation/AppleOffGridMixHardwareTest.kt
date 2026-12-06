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
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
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

private typealias EdgeCodes = Triple<Int, Int, Int>

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleOffGridMixHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a frame half a slot either side of a dissolve's edges is the export frame covering it`() =
    runTest(timeout = TIMEOUT) {
      val plain = flatClip(PLAIN, "plain")
      val other = flatClip(OTHER, "other")
      val edit =
        compositionOf {
          clip(plain) { trim(Duration.ZERO, 1.seconds) }
          clip(other) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }

      assertEdgesCovered(edit, "two clips", drawnByCompositor = true)
    }

  @Test
  fun `a frame half a slot either side of a still dissolve's edges is the export frame covering it`() =
    runTest(timeout = TIMEOUT) {
      val still = ImageSource.ofPath(photoFixture("filmstrip-off-grid-still", PHOTO_SIZE, STILL))
      val plain = flatClip(PLAIN, "plain")
      val clipToStill =
        compositionOf {
          clip(plain) { trim(Duration.ZERO, 1.seconds) }
          image(still, 1.seconds) { transitionIn(TransitionKind.Dissolve, WINDOW) }
        }
      val stillToClip =
        compositionOf {
          image(still, 1.seconds)
          clip(plain) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }

      assertEdgesCovered(clipToStill, "clip to still", drawnByCompositor = false)
      assertEdgesCovered(stillToClip, "still to clip", drawnByCompositor = false)
    }

  @Test
  fun `a frame half a slot either side of the cut inside a fade through is the export frame covering it`() =
    runTest(timeout = TIMEOUT) {
      val plain = flatClip(PLAIN, "plain")
      val other = flatClip(OTHER, "other")
      val edit =
        compositionOf {
          clip(plain) { trim(Duration.ZERO, 1.seconds) }
          clip(other) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.FadeThrough(COLOUR), FADE)
          }
        }
      val cut =
        outputSlotOf(
          resolvedOf(edit)
            .videoTrack
            ?.clips
            .orEmpty()[1]
            .span.start,
          RATE,
        )

      withExport(edit, "fade-through") { read ->
        assertSeparated(read.at(OUTSIDE), read.at(cut - 1))
        assertCovered(edit, read, listOf(cut), "the fade through")
      }
    }

  private suspend fun assertEdgesCovered(
    edit: Composition,
    name: String,
    drawnByCompositor: Boolean,
  ) {
    val window =
      checkNotNull(
        resolvedOf(edit)
          .videoTrack
          ?.clips
          .orEmpty()[1]
          .transitionIn,
      )
    resolvedOf(edit).toAvComposition().drawnByCompositor shouldBe drawnByCompositor
    withExport(edit, name.replace(' ', '-')) { read ->
      assertSeparated(read.at(window.slots.first - 1), read.at(window.slots.first))
      assertCovered(edit, read, listOf(window.slots.first, window.slots.last + 1), name)
    }
  }

  private suspend fun assertCovered(
    edit: Composition,
    read: Read,
    edges: List<Long>,
    name: String,
  ) {
    val resolved = resolvedOf(edit)
    edges.forEach { edge ->
      listOf(-JUST_UNDER_HALF_SLOT, JUST_UNDER_HALF_SLOT).forEach { offset ->
        val at = outputSlotTime(edge, RATE) + offset
        val lowered = resolved.toAvComposition()
        val shown = frameOf(lowered.composition, lowered.videoComposition, at, inFileCodes = true).average(LEFT, MIDDLE)
        withClue("$name at $at") { lowered.chainFailure().shouldBeNull() }
        val covering = coveringSlot(at)
        assertNear(shown, read.at(covering), "$name at $at against the export at slot $covering")
      }
    }
  }

  private fun coveringSlot(at: Duration): Long {
    val nearest = outputSlotOf(at, RATE)
    return if (outputSlotTime(nearest, RATE) > at) nearest - 1 else nearest
  }

  private fun assertNear(
    read: EdgeCodes,
    expected: EdgeCodes,
    what: String,
  ) {
    withClue("$what read $read against $expected") { (widest(read, expected) <= READ_TOLERANCE).shouldBeTrue() }
  }

  private fun assertSeparated(
    one: EdgeCodes,
    other: EdgeCodes,
  ) {
    withClue("neighbouring slots must differ by more than twice the read tolerance: $one against $other") {
      (widest(one, other) > 2 * READ_TOLERANCE).shouldBeTrue()
    }
  }

  private fun widest(
    one: EdgeCodes,
    other: EdgeCodes,
  ): Int = maxOf(abs(one.first - other.first), abs(one.second - other.second), abs(one.third - other.third))

  private suspend fun resolvedOf(composition: Composition): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, SPEC)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun withExport(
    composition: Composition,
    name: String,
    body: suspend (Read) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-off-grid-$name.mp4"
    filmstrip.exportOrFail(composition, SPEC, path)
    try {
      body(Read(path, videoSamplesOf(path).map { it.at }))
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private suspend fun flatClip(
    colour: EdgeCodes,
    name: String,
  ): MediaSource {
    val path = TestScratch.directory + "filmstrip-apple-off-grid-source-$name.mp4"
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
      withContext(Dispatchers.Default) {
        writeTaggedBars(
          path,
          FLAT_FRAMES,
          AVVideoColorPrimaries_ITU_R_709_2.orEmpty(),
          AVVideoYCbCrMatrix_ITU_R_709_2.orEmpty(),
          listOf(colour),
        )
      }
    }
    return MediaSource.ofPath(path)
  }

  private class Read(
    private val path: String,
    private val times: List<Duration>,
  ) {
    fun at(slot: Long): EdgeCodes =
      frameOf(
        AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null),
        null,
        times[slot.toInt()],
        inFileCodes = true,
      ).average(LEFT, MIDDLE)
  }

  private companion object {
    const val FLAT_FRAMES = 36
    const val OUTSIDE = 3L
    const val LEFT = 0.4375f
    const val MIDDLE = 0.5f
    const val READ_TOLERANCE = 4
    val RATE = FrameRate.of(30)
    val JUST_UNDER_HALF_SLOT: Duration = outputSlotTime(1, RATE) / 2 - 1.milliseconds
    val PLAIN = Triple(30, 180, 90)
    val OTHER = Triple(200, 60, 150)
    val STILL = Triple(170, 120, 90)
    val COLOUR = ArgbColor(0xFF000000L or (200L shl 16) or (40L shl 8) or 160L)
    val PHOTO_SIZE = Size(640, 360)
    val WINDOW = 200.milliseconds
    val FADE = 400.milliseconds
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(RATE)
  }
}
