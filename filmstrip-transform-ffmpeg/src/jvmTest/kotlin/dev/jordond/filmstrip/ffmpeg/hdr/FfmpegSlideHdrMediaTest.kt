package dev.jordond.filmstrip.ffmpeg.hdr

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.ffmpeg.support.CombFixture
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.Move
import dev.jordond.filmstrip.ffmpeg.support.Planes
import dev.jordond.filmstrip.ffmpeg.support.assertMovedFrame
import dev.jordond.filmstrip.ffmpeg.support.extentIn
import dev.jordond.filmstrip.ffmpeg.support.moveSlotsOf
import dev.jordond.filmstrip.ffmpeg.support.offsetAt
import dev.jordond.filmstrip.ffmpeg.support.planes
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegSlideHdrMediaTest {
  private val frames = FilterFrames()
  private val spec = COLOR_READ_HDR_SPEC.withFrameRate(FrameRate.of(RATE))
  private val toneMapped = ExportSpec(hdr = HdrMode.ToneMapToSdr).withFrameRate(FrameRate.of(RATE))

  @Test
  fun `a kept PQ clip slides in over another by whole pixels with no light conversion`() =
    runTest(timeout = TIMEOUT) { assertClipMove(HdrTransfer.Pq, Move.Slide, TransitionEdge.Start) }

  @Test
  fun `a kept PQ clip pushes another out by whole pixels with no light conversion`() =
    runTest(timeout = TIMEOUT) { assertClipMove(HdrTransfer.Pq, Move.Push, TransitionEdge.Bottom) }

  @Test
  fun `a kept HLG clip slides in over another by whole pixels with no light conversion`() =
    runTest(timeout = TIMEOUT) { assertClipMove(HdrTransfer.Hlg, Move.Slide, TransitionEdge.Top) }

  @Test
  fun `a kept HLG clip pushes another out by whole pixels with no light conversion`() =
    runTest(timeout = TIMEOUT) { assertClipMove(HdrTransfer.Hlg, Move.Push, TransitionEdge.End) }

  @Test
  fun `a kept PQ last clip's transition out slides the fill in over the still clip`() =
    runTest(timeout = TIMEOUT) { assertMoveOut(Move.Slide, TransitionEdge.End) }

  @Test
  fun `a kept PQ last clip's transition out pushes the clip out ahead of the fill`() =
    runTest(timeout = TIMEOUT) { assertMoveOut(Move.Push, TransitionEdge.Top) }

  @Test
  fun `a PQ clip tone mapped to SDR pushes another out by whole pixels`() =
    runTest(timeout = TIMEOUT) {
      val from = TransitionEdge.Start
      val first = MediaSource.ofPath(CombFixture.Forward.writeHdr(CLIP_SIZE, RATE, HdrTransfer.Pq).absolutePath)
      val second = MediaSource.ofPath(CombFixture.Across.writeHdr(CLIP_SIZE, RATE, HdrTransfer.Pq).absolutePath)
      val composition =
        compositionOf {
          clip(first)
          clip(second) { transitionIn(TransitionKind.Push(from), WINDOW) }
        }
      val window = windowOf(composition, toneMapped) { it[1].transitionIn }
      val earlier = toneMappedAt(composition, window.slots.first - 1)
      val later = toneMappedAt(composition, window.slots.last + 1)
      val extent = from.extentIn(CLIP_SIZE)
      val slots = moveSlotsOf(window, extent)

      listOf(slots.even, slots.odd).forEach { slot ->
        val offset = offsetAt(window, slot, extent)
        assertMovedFrame(toneMappedAt(composition, slot), earlier, later, Move.Push, from, offset, "tone mapped $slot")
      }
    }

  private suspend fun toneMappedAt(
    composition: Composition,
    slot: Long,
  ): Planes = frames.planesAt(composition, slot.toInt(), toneMapped).planes()

  private suspend fun windowOf(
    composition: Composition,
    on: ExportSpec,
    edge: (List<ResolvedClip>) -> ResolvedTransition?,
  ): ResolvedTransition =
    edge(
      frames.engine
        .resolve(composition, on)
        .shouldBeInstanceOf<ResolveResult.Resolved>()
        .composition.tracks
        .first()
        .clips,
    ).shouldNotBeNull()

  private suspend fun assertMoveOut(
    move: Move,
    from: TransitionEdge,
  ) {
    val clip = MediaSource.ofPath(CombFixture.Forward.writeHdr(CLIP_SIZE, RATE, HdrTransfer.Pq).absolutePath)
    val kind = if (move == Move.Slide) TransitionKind.Slide(from) else TransitionKind.Push(from)
    val composition =
      compositionOf {
        clip(clip) { transitionOut(kind, WINDOW) }
        fill(Fill.Solid(FILL))
      }
    val window = windowOf(composition, spec) { it.last().transitionOut }
    val still = read(composition, window.slots.first - 1)
    val colour = read(composition, window.slots.last)
    val extent = from.extentIn(CLIP_SIZE)
    val slots = moveSlotsOf(window, extent)

    listOf(slots.even, slots.odd).forEach { slot ->
      val offset = offsetAt(window, slot, extent)
      assertMovedFrame(read(composition, slot), still, colour, move, from, offset, "PQ $move out at slot $slot")
    }
  }

  private suspend fun read(
    composition: Composition,
    slot: Long,
  ): Planes =
    frames.tenBitPlanesAt(composition, slot.toInt(), spec).also {
      withClue("the export keeps the clip size") { it.size shouldBe CLIP_SIZE }
    }

  private suspend fun assertClipMove(
    transfer: HdrTransfer,
    move: Move,
    from: TransitionEdge,
  ) {
    val first = MediaSource.ofPath(CombFixture.Forward.writeHdr(CLIP_SIZE, RATE, transfer).absolutePath)
    val second = MediaSource.ofPath(CombFixture.Across.writeHdr(CLIP_SIZE, RATE, transfer).absolutePath)
    val kind = if (move == Move.Slide) TransitionKind.Slide(from) else TransitionKind.Push(from)
    val composition =
      compositionOf {
        clip(first)
        clip(second) { transitionIn(kind, WINDOW) }
      }
    val window =
      frames.engine
        .resolve(composition, spec)
        .shouldBeInstanceOf<ResolveResult.Resolved>()
        .composition.tracks
        .first()
        .clips[1]
        .transitionIn
        .shouldNotBeNull()
    val earlier = read(compositionOf { clip(first) }, PLAIN_SLOT)
    val later = read(compositionOf { clip(second) }, PLAIN_SLOT)
    val extent = from.extentIn(CLIP_SIZE)
    val slots = moveSlotsOf(window, extent)

    listOf(slots.even, slots.odd).forEach { slot ->
      val offset = offsetAt(window, slot, extent)
      assertMovedFrame(read(composition, slot), earlier, later, move, from, offset, "$transfer slot $slot")
    }
  }

  private companion object {
    const val RATE = 25
    const val PLAIN_SLOT = 5L
    val WINDOW = 480.milliseconds
    val CLIP_SIZE = Size(322, 194)
    val FILL = ArgbColor(0xFFFF00FF.toInt())
  }
}
