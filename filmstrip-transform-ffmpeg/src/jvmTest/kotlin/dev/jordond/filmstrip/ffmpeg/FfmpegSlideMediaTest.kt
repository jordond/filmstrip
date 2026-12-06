package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.CombFixture
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.Move
import dev.jordond.filmstrip.ffmpeg.support.Planes
import dev.jordond.filmstrip.ffmpeg.support.assertMovedFrame
import dev.jordond.filmstrip.ffmpeg.support.assertSamePlanes
import dev.jordond.filmstrip.ffmpeg.support.edgeAt
import dev.jordond.filmstrip.ffmpeg.support.extentIn
import dev.jordond.filmstrip.ffmpeg.support.moveSlotsOf
import dev.jordond.filmstrip.ffmpeg.support.offsetAt
import dev.jordond.filmstrip.ffmpeg.support.planes
import dev.jordond.filmstrip.ffmpeg.support.revealsAt
import dev.jordond.filmstrip.ffmpeg.support.wipeSlotsOf
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegSlideMediaTest {
  private val frames = FilterFrames()
  private val spec = ExportSpec().withFrameRate(FrameRate.of(RATE))
  private val forward = MediaSource.ofPath(CombFixture.Forward.write(CLIP_SIZE, RATE).absolutePath)
  private val across = MediaSource.ofPath(CombFixture.Across.write(CLIP_SIZE, RATE).absolutePath)

  private suspend fun clipsOf(composition: Composition): List<ResolvedClip> =
    frames.engine
      .resolve(composition, spec)
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition.tracks
      .first()
      .clips

  private suspend fun read(
    composition: Composition,
    slot: Long,
  ): Planes {
    val frame = frames.planesAt(composition, slot.toInt(), spec)
    withClue("the export keeps the clip size") { Size(frame.width, frame.height) shouldBe CLIP_SIZE }
    return frame.planes()
  }

  private suspend fun plain(source: MediaSource): Planes = read(compositionOf { clip(source) }, PLAIN_SLOT)

  private suspend fun fillColour(): Planes {
    val faded =
      compositionOf {
        clip(forward) { transitionOut(TransitionKind.Dissolve, WINDOW) }
        fill(Fill.Solid(FILL))
      }
    val tail =
      clipsOf(faded)
        .last()
        .transitionOut
        .shouldNotBeNull()
    return read(faded, tail.slots.last)
  }

  private fun kindOf(
    move: Move,
    from: TransitionEdge,
  ): TransitionKind = if (move == Move.Slide) TransitionKind.Slide(from) else TransitionKind.Push(from)

  private suspend fun assertAtSlots(
    composition: Composition,
    window: ResolvedTransition,
    move: Move,
    from: TransitionEdge,
    earlier: Planes,
    later: Planes,
  ) {
    val extent = from.extentIn(CLIP_SIZE)
    val slots = moveSlotsOf(window, extent)
    val offsets = listOf(slots.even, slots.odd, slots.third).map { offsetAt(window, it, extent) }
    withClue("the three slots read three different offsets $offsets") { offsets.toSet().size shouldBe 3 }
    listOf(slots.even, slots.odd, slots.third).forEach { slot ->
      val offset = offsetAt(window, slot, extent)
      assertMovedFrame(read(composition, slot), earlier, later, move, from, offset, "slot $slot")
    }
  }

  private suspend fun assertClipMove(
    move: Move,
    from: TransitionEdge,
  ) {
    val composition =
      compositionOf {
        clip(forward)
        clip(across) { transitionIn(kindOf(move, from), WINDOW) }
      }
    val window = clipsOf(composition)[1].transitionIn.shouldNotBeNull()

    assertAtSlots(composition, window, move, from, plain(forward), plain(across))
  }

  @Test
  fun `a clip slides in from the start at the shared offset`() =
    runTest(timeout = TIMEOUT) { assertClipMove(Move.Slide, TransitionEdge.Start) }

  @Test
  fun `a clip slides in from the top at the shared offset`() =
    runTest(timeout = TIMEOUT) { assertClipMove(Move.Slide, TransitionEdge.Top) }

  @Test
  fun `a clip slides in from the end at the shared offset`() =
    runTest(timeout = TIMEOUT) { assertClipMove(Move.Slide, TransitionEdge.End) }

  @Test
  fun `a clip slides in from the bottom at the shared offset`() =
    runTest(timeout = TIMEOUT) { assertClipMove(Move.Slide, TransitionEdge.Bottom) }

  @Test
  fun `a clip pushes in from the start at the shared offset`() =
    runTest(timeout = TIMEOUT) { assertClipMove(Move.Push, TransitionEdge.Start) }

  @Test
  fun `a clip pushes in from the top at the shared offset`() =
    runTest(timeout = TIMEOUT) { assertClipMove(Move.Push, TransitionEdge.Top) }

  @Test
  fun `a clip pushes in from the end at the shared offset`() =
    runTest(timeout = TIMEOUT) { assertClipMove(Move.Push, TransitionEdge.End) }

  @Test
  fun `a clip pushes in from the bottom at the shared offset`() =
    runTest(timeout = TIMEOUT) { assertClipMove(Move.Push, TransitionEdge.Bottom) }

  @Test
  fun `a push at an odd offset sets the last line of one side beside the first of the other`() =
    runTest(timeout = TIMEOUT) {
      listOf(TransitionEdge.Start, TransitionEdge.Top).forEach { from ->
        val composition =
          compositionOf {
            clip(forward)
            clip(across) { transitionIn(TransitionKind.Push(from), WINDOW) }
          }
        val window = clipsOf(composition)[1].transitionIn.shouldNotBeNull()
        val extent = from.extentIn(CLIP_SIZE)
        val slot = moveSlotsOf(window, extent).odd
        val offset = offsetAt(window, slot, extent)
        val frame = read(composition, slot)
        val earlier = plain(forward)
        val later = plain(across)

        withClue("$from at the odd offset $offset") {
          offset % 2 shouldBe 1
          if (from == TransitionEdge.Start) {
            for (y in 0 until CLIP_SIZE.height) {
              frame.luma(offset - 1, y) shouldBe later.luma(CLIP_SIZE.width - 1, y)
              frame.luma(offset, y) shouldBe earlier.luma(0, y)
            }
          } else {
            for (x in 0 until CLIP_SIZE.width) {
              frame.luma(x, offset - 1) shouldBe later.luma(x, CLIP_SIZE.height - 1)
              frame.luma(x, offset) shouldBe earlier.luma(x, 0)
            }
          }
        }
      }
    }

  @Test
  fun `a first clip slides and pushes in over the fill`() =
    runTest(timeout = TIMEOUT) {
      listOf(Move.Slide to TransitionEdge.Top, Move.Push to TransitionEdge.End).forEach { (move, from) ->
        val composition =
          compositionOf {
            clip(forward) { transitionIn(kindOf(move, from), WINDOW) }
            fill(Fill.Solid(FILL))
          }
        val window =
          clipsOf(composition)
            .first()
            .transitionIn
            .shouldNotBeNull()

        assertAtSlots(composition, window, move, from, fillColour(), plain(forward))
      }
    }

  @Test
  fun `a last clip's transition out slides the fill in over the still clip`() =
    runTest(timeout = TIMEOUT) { assertMoveOut(Move.Slide, TransitionEdge.Start) }

  @Test
  fun `a last clip's transition out pushes the clip out ahead of the fill`() =
    runTest(timeout = TIMEOUT) { assertMoveOut(Move.Push, TransitionEdge.Bottom) }

  private suspend fun assertMoveOut(
    move: Move,
    from: TransitionEdge,
  ) {
    val composition =
      compositionOf {
        clip(forward) { transitionOut(kindOf(move, from), WINDOW) }
        fill(Fill.Solid(FILL))
      }
    val window =
      clipsOf(composition)
        .last()
        .transitionOut
        .shouldNotBeNull()
    val colour = fillColour()

    assertAtSlots(composition, window, move, from, plain(forward), colour)
    assertSamePlanes(read(composition, window.slots.last), colour, "the last slot of the tail is the colour")
  }

  @Test
  fun `a frame one slot outside the window equals the same edit with no transition`() =
    runTest(timeout = TIMEOUT) {
      val slid =
        compositionOf {
          clip(forward)
          clip(across) { transitionIn(TransitionKind.Slide(TransitionEdge.Start), WINDOW) }
        }
      val window = clipsOf(slid)[1].transitionIn.shouldNotBeNull()
      val plainCut =
        compositionOf {
          clip(forward)
          clip(across)
        }
      val before = window.slots.first - 1
      assertSamePlanes(read(slid, before), read(plainCut, before), "the clip slide's slot before the window")

      val pushedIn =
        compositionOf {
          clip(forward) { transitionIn(TransitionKind.Push(TransitionEdge.Top), WINDOW) }
          fill(Fill.Solid(FILL))
        }
      val opening =
        clipsOf(pushedIn)
          .first()
          .transitionIn
          .shouldNotBeNull()
      val after = opening.slots.last + 1
      val unopened =
        compositionOf {
          clip(forward)
          fill(Fill.Solid(FILL))
        }
      assertSamePlanes(read(pushedIn, after), read(unopened, after), "the first clip's slot after its push in")

      val slidOut =
        compositionOf {
          clip(forward) { transitionOut(TransitionKind.Slide(TransitionEdge.End), WINDOW) }
          fill(Fill.Solid(FILL))
        }
      val tail =
        clipsOf(slidOut)
          .last()
          .transitionOut
          .shouldNotBeNull()
      val held = tail.slots.first - 1
      assertSamePlanes(read(slidOut, held), read(unopened, held), "the last clip's slot before its slide out")
    }

  @Test
  fun `a slide beside a dissolve and a wipe in one track each draw over their own window`() =
    runTest(timeout = TIMEOUT) {
      val wipeFrom = TransitionEdge.Top
      val slideFrom = TransitionEdge.End
      val composition =
        compositionOf {
          clip(forward)
          clip(across) { transitionIn(TransitionKind.Dissolve, WINDOW) }
          clip(forward) { transitionIn(TransitionKind.Wipe(wipeFrom), WINDOW) }
          clip(across) { transitionIn(TransitionKind.Slide(slideFrom), WINDOW) }
        }
      val clips = clipsOf(composition)
      val dissolve = clips[1].transitionIn.shouldNotBeNull()
      val wipe = clips[2].transitionIn.shouldNotBeNull()
      val slide = clips[3].transitionIn.shouldNotBeNull()
      val first = plain(forward)
      val second = plain(across)

      val slideSlot = moveSlotsOf(slide, slideFrom.extentIn(CLIP_SIZE)).odd
      val offset = offsetAt(slide, slideSlot, slideFrom.extentIn(CLIP_SIZE))
      assertMovedFrame(read(composition, slideSlot), first, second, Move.Slide, slideFrom, offset, "the slide")

      val wipeSlot = wipeSlotsOf(wipe, wipeFrom.extentIn(CLIP_SIZE)).odd
      val edge = edgeAt(wipe, wipeSlot, wipeFrom.extentIn(CLIP_SIZE))
      val wiped = read(composition, wipeSlot)
      for (y in 0 until CLIP_SIZE.height) {
        val x = CLIP_SIZE.width / 2
        val expected = if (wipeFrom.revealsAt(x, y, edge, CLIP_SIZE)) first.luma(x, y) else second.luma(x, y)
        withClue("the wipe at ($x,$y)") { wiped.luma(x, y) shouldBe expected }
      }

      val dissolveSlot = (dissolve.slots.first + dissolve.slots.last) / 2
      val share = transitionProgressAt(dissolveSlot, dissolve.slots, dissolve.easing)
      val dissolved = read(composition, dissolveSlot)
      for (y in 0 until CLIP_SIZE.height step PROBE_STEP) {
        for (x in 0 until CLIP_SIZE.width step PROBE_STEP) {
          withClue("the dissolve at ($x,$y) and share $share") {
            dissolved.luma(x, y) shouldBe dissolvedCode(first.luma(x, y), second.luma(x, y), share)
          }
        }
      }
    }

  private companion object {
    const val RATE = 25
    const val PLAIN_SLOT = 5L
    const val PROBE_STEP = 7
    val WINDOW = 480.milliseconds
    val CLIP_SIZE = Size(322, 194)
    val FILL = ArgbColor(0xFFFF00FF.toInt())
  }
}
