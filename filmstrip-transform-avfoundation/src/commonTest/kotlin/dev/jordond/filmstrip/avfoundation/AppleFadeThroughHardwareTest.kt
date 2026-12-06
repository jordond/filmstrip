package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.invert
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.negotiation.TRANSITION_HDR_PENDING
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_709_2
import platform.AVFoundation.AVVideoColorPrimaries_SMPTE_C
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_601_4
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_709_2
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleFadeThroughHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a fade through a colour mixes each side toward the colour on the filter route`() =
    runTest(timeout = TIMEOUT) {
      val flat = flatClip(PLAIN, "plain", FLAT_FRAMES)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(flat)) { trim(Duration.ZERO, 1.seconds) }
          clip(MediaSource.ofPath(flat)) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
          }
        }

      withExport(composition, "filter") { read ->
        drawnByCompositor(composition) shouldBe false
        read.frames shouldBe 2 * RATE
        val clip = read.at(5)
        assertSeparated(clip, AUTHORED)
        assertNear(read.at(OUT.last.toInt()), AUTHORED, "the pure colour slot")
        listOf(OUT.first - 1, INTO.last + 1).forEach { assertNear(read.at(it.toInt()), clip, "slot $it is the clip") }
        assertRamp(read, OUT, rising = false) { clip }
        assertRamp(read, INTO, rising = true) { clip }
      }
    }

  @Test
  fun `a composition effect leaves the colour of a fade through as authored`() =
    runTest(timeout = TIMEOUT) {
      val flat = flatClip(PLAIN, "plain", FLAT_FRAMES)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(flat)) { trim(Duration.ZERO, 1.seconds) }
          clip(MediaSource.ofPath(flat)) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
          }
          effects { invert() }
        }

      withExport(composition, "invert") { read ->
        assertNear(read.at(OUT.last.toInt()), AUTHORED, "the pure colour slot")
        val graded = read.at(5)
        assertRamp(read, OUT, rising = false) { graded }
      }
    }

  @Test
  fun `a letterboxed clip's bar fades by the same figure as its picture`() =
    runTest(timeout = TIMEOUT) {
      val flat = flatClip(PLAIN, "plain", FLAT_FRAMES)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(flat)) {
            effects { crop(AspectRatio.Portrait, fit = Fit.Contain) }
            transitionOut(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
          }
          fill(Fill.Solid(ArgbColor.White))
        }

      withExport(composition, "bars") { read ->
        listOf(BAR_Y, MIDDLE).forEach { y ->
          val clip = read.at(5, y = y)
          assertSeparated(clip, AUTHORED)
          assertRamp(read, LAST_OUT, rising = false, y = y) { clip }
        }
      }
    }

  @Test
  fun `a first clip dissolves from the fill and a last clip dissolves to it`() =
    runTest(timeout = TIMEOUT) {
      val flat = flatClip(PLAIN, "plain", FLAT_FRAMES)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(flat)) {
            transitionIn(TransitionKind.Dissolve, 400.milliseconds)
            transitionOut(TransitionKind.Dissolve, 400.milliseconds)
          }
          fill(Fill.Solid(COLOUR))
        }

      withExport(composition, "dissolve") { read ->
        val clip = read.at(18)
        assertSeparated(clip, AUTHORED)
        assertRamp(read, 0L..11L, rising = true) { clip }
        assertRamp(read, LAST_OUT, rising = false) { clip }
        assertNear(read.at(read.frames - 1), AUTHORED, "the last frame is the fill")
      }
    }

  @Test
  fun `a last clip's fade through plays over its tail and ends on the colour`() =
    runTest(timeout = TIMEOUT) {
      val flat = flatClip(PLAIN, "plain", FLAT_FRAMES)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(flat)) { transitionOut(TransitionKind.FadeThrough(COLOUR), 800.milliseconds) }
        }

      withExport(composition, "last") { read ->
        read.frames shouldBe FLAT_FRAMES
        val clip = read.at(5)
        assertSeparated(clip, AUTHORED)
        assertNear(read.at(read.frames - 1), AUTHORED, "the last frame is the colour")
        assertNear(read.at(LAST_OUT.first.toInt() - 1), clip, "the slot before the tail")
        assertRamp(read, LAST_OUT, rising = false) { clip }
      }
    }

  @Test
  fun `a trailing plain solid folds into the colour the last clip fades to`() =
    runTest(timeout = TIMEOUT) {
      val flat = flatClip(PLAIN, "plain", FLAT_FRAMES)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(flat)) { trim(Duration.ZERO, 1.seconds) }
          solid(COLOUR, 400.milliseconds) { transitionIn(TransitionKind.Dissolve, 400.milliseconds) }
        }

      withExport(composition, "solid") { read ->
        read.frames shouldBe RATE
        val clip = read.at(5)
        assertSeparated(clip, AUTHORED)
        assertNear(read.at(read.frames - 1), AUTHORED, "the last frame is the colour")
        assertRamp(read, OUT, rising = false) { clip }
      }
    }

  @Test
  fun `a fade through mixes an sd clip on the compositor route`() =
    runTest(timeout = TIMEOUT) {
      val sd = flatClip(PLAIN, "sd", FLAT_FRAMES, sd = true)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(sd)) { trim(Duration.ZERO, 1.seconds) }
          clip(MediaSource.ofPath(sd)) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
          }
        }

      withExport(composition, "sd") { read ->
        drawnByCompositor(composition) shouldBe true
        val clip = read.at(5)
        assertSeparated(clip, AUTHORED)
        assertNear(read.at(OUT.last.toInt()), AUTHORED, "the pure colour slot")
        assertRamp(read, OUT, rising = false) { clip }
        assertRamp(read, INTO, rising = true) { clip }
      }
    }

  @Test
  fun `a fade through mixes a tone mapped hdr clip on the compositor route`() =
    runTest(timeout = TIMEOUT) {
      val hdr = hdrFixture(HdrTransfer.Pq)

      fun timeline(faded: Boolean): Composition =
        compositionOf {
          clip(MediaSource.ofPath(hdr)) { trim(Duration.ZERO, 500.milliseconds) }
          clip(MediaSource.ofPath(hdr)) {
            trim(Duration.ZERO, 500.milliseconds)
            if (faded) transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
          }
        }

      withExport(timeline(faded = false), "hdr-plain", MAPPED) { plain ->
        withExport(timeline(faded = true), "hdr-faded", MAPPED) { read ->
          drawnByCompositor(timeline(faded = true), MAPPED) shouldBe true
          read.frames shouldBe plain.frames
          val out = 3L..14L
          val into = 15L..26L
          assertNear(read.at(out.last.toInt()), AUTHORED, "the pure colour slot")
          listOf(out.first - 1, into.last + 1).forEach {
            assertNear(read.at(it.toInt()), plain.at(it.toInt()), "slot $it is the clip")
          }
          assertRamp(read, out, rising = false) { slot -> plain.at(slot) }
          assertRamp(read, into, rising = true) { slot -> plain.at(slot) }
        }
      }
    }

  @Test
  fun `a fade through on a kept hdr grade is refused and plans once tone mapped`() =
    runTest(timeout = TIMEOUT) {
      val hdr = hdrFixture(HdrTransfer.Pq)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(hdr)) { trim(Duration.ZERO, 500.milliseconds) }
          clip(MediaSource.ofPath(hdr)) {
            trim(Duration.ZERO, 500.milliseconds)
            transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
          }
        }

      val kept = withContext(Dispatchers.Default) { filmstrip.plan(composition, ExportSpec(hdr = HdrMode.KeepHdr)) }
      val refusal = kept.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
      refusal.shouldBeInstanceOf<FilmstripError.InvalidComposition>().run {
        problem shouldBe CompositionProblem.TransitionUnsupported
        message shouldBe TRANSITION_HDR_PENDING
      }

      val mapped = withContext(Dispatchers.Default) { filmstrip.plan(composition, MAPPED) }
      (mapped is Verdict.Capable || mapped is Verdict.Degraded).shouldBeTrue()
    }

  private suspend fun withExport(
    composition: Composition,
    name: String,
    spec: ExportSpec = SPEC,
    body: suspend (Read) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-fade-$name.mp4"
    filmstrip.exportOrFail(composition, spec, path)
    try {
      body(Read(path, videoSamplesOf(path).map { it.at }))
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private suspend fun drawnByCompositor(
    composition: Composition,
    spec: ExportSpec = SPEC,
  ): Boolean =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      val resolved: ResolvedComposition =
        when (val result = avFoundationExportEngine(components).resolve(composition, spec)) {
          is ResolveResult.Refused -> error(result.error.message)
          is ResolveResult.Resolved -> result.composition
        }
      resolved.toAvComposition().drawnByCompositor
    }

  private fun assertRamp(
    read: Read,
    slots: LongRange,
    rising: Boolean,
    y: Float = MIDDLE,
    clipAt: (Int) -> Triple<Int, Int, Int>,
  ) {
    val count = (slots.last - slots.first + 1).toInt()
    listOf(count / 4 - 1, count / 2 - 1, count * 3 / 4 - 1).forEach { offset ->
      val slot = slots.first.toInt() + offset
      val progress = transitionProgressAt(slot.toLong(), slots, Easing.Linear)
      val clip = clipAt(slot)
      val expected = if (rising) mixed(AUTHORED, clip, progress) else mixed(clip, AUTHORED, progress)
      assertNear(read.at(slot, y = y), expected, "slot $slot at progress $progress")
    }
  }

  private fun mixed(
    from: Triple<Int, Int, Int>,
    to: Triple<Int, Int, Int>,
    progress: Double,
  ): Triple<Int, Int, Int> =
    Triple(
      dissolvedCode(from.first, to.first, progress),
      dissolvedCode(from.second, to.second, progress),
      dissolvedCode(from.third, to.third, progress),
    )

  private fun assertNear(
    read: Triple<Int, Int, Int>,
    expected: Triple<Int, Int, Int>,
    what: String,
  ) {
    withClue("$what read $read against $expected") {
      listOf(read.first - expected.first, read.second - expected.second, read.third - expected.third).forEach {
        (abs(it) <= READ_TOLERANCE).shouldBeTrue()
      }
    }
  }

  private fun assertSeparated(
    clip: Triple<Int, Int, Int>,
    colour: Triple<Int, Int, Int>,
  ) {
    withClue("a wrong weight of a tenth must miss by more than twice the read tolerance: $clip against $colour") {
      val widest =
        maxOf(abs(clip.first - colour.first), abs(clip.second - colour.second), abs(clip.third - colour.third))
      (widest * WEIGHT_STEP > 2 * READ_TOLERANCE).shouldBeTrue()
    }
  }

  private suspend fun flatClip(
    colour: Triple<Int, Int, Int>,
    name: String,
    frames: Int,
    sd: Boolean = false,
  ): String {
    val path = TestScratch.directory + "filmstrip-apple-fade-source-$name.mp4"
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
      withContext(Dispatchers.Default) {
        val primaries = if (sd) AVVideoColorPrimaries_SMPTE_C else AVVideoColorPrimaries_ITU_R_709_2
        val matrix = if (sd) AVVideoYCbCrMatrix_ITU_R_601_4 else AVVideoYCbCrMatrix_ITU_R_709_2
        writeTaggedBars(path, frames, primaries.orEmpty(), matrix.orEmpty(), listOf(colour))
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
    ): Triple<Int, Int, Int> =
      frameOf(AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null), null, times[slot], inFileCodes = true)
        .average(x, y)
  }

  private companion object {
    const val RATE = 30
    const val FLAT_FRAMES = 36
    const val LEFT = 0.4375f
    const val MIDDLE = 0.5f
    const val BAR_Y = 0.1f
    const val READ_TOLERANCE = 4
    const val WEIGHT_STEP = 0.1
    val PLAIN = Triple(30, 180, 90)
    val AUTHORED = Triple(200, 40, 160)
    val COLOUR = ArgbColor(0xFF000000L or (200L shl 16) or (40L shl 8) or 160L)
    val OUT = 18L..29L
    val INTO = 30L..41L
    val LAST_OUT = 24L..35L
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(FrameRate.of(RATE))
    val MAPPED = SPEC.withHdr(HdrMode.ToneMapToSdr)
  }
}
