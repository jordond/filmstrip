package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.eightBitFrameCodesCovering
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidWipePreviewMediaTest {
  private val rate = AndroidClipParity.frameRate

  @Test
  fun aReadbackAtAMiddleSlotOfAWipeEqualsTheExportedFrame() = assertReadback(TransitionKind.Wipe(TransitionEdge.Start))

  @Test
  fun aReadbackAtAMiddleSlotOfASlideEqualsTheExportedFrame() =
    assertReadback(TransitionKind.Slide(TransitionEdge.Bottom))

  @Test
  fun aReadbackAtAMiddleSlotOfAPushEqualsTheExportedFrame() = assertReadback(TransitionKind.Push(TransitionEdge.End))

  @Test
  fun aThumbnailAtAMiddleSlotOfAWipeEqualsTheExportedFrame() = assertThumbnail(TransitionKind.Wipe(TransitionEdge.Top))

  @Test
  fun aThumbnailAtAMiddleSlotOfASlideEqualsTheExportedFrame() =
    assertThumbnail(TransitionKind.Slide(TransitionEdge.End))

  @Test
  fun aThumbnailAtAMiddleSlotOfAPushEqualsTheExportedFrame() =
    assertThumbnail(TransitionKind.Push(TransitionEdge.Start))

  private fun assertReadback(kind: TransitionKind) =
    contractTest { scope ->
      val edit = edit(kind)
      val engine = AndroidClipParity.createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the transition to be presentable") { recorder.lastState.hasComposition }

        val shown = engine.readback.awaitFrame(MIDDLE).asTestFrame()

        assertSameSeam(exportFrame(edit, MIDDLE), shown, kind, "the readback")
      }
    }

  private fun assertThumbnail(kind: TransitionKind) =
    contractTest { scope ->
      val edit = edit(kind)
      val source =
        Media3ThumbnailSource(
          scope = scope,
          context = contractContext(),
          planner = Media3ThumbnailPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
        )

      val thumbnail = source.awaitThumbnail(ThumbnailRequest(edit, MIDDLE, FRAME.height, 1L, precise = true))
      try {
        val shown = TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))

        assertSameSeam(exportFrame(edit, thumbnail.presentationTime), shown, kind, "the thumbnail")
      } finally {
        thumbnail.image.close()
      }
    }

  private suspend fun assertSameSeam(
    exported: TestFrame,
    shown: TestFrame,
    kind: TransitionKind,
    what: String,
  ) {
    val (from, edge) = edgeOf(kind)
    val vertical = from == TransitionEdge.Top || from == TransitionEdge.Bottom
    val reversed = from == TransitionEdge.End || from == TransitionEdge.Bottom
    val extent = if (vertical) shown.size.height else shown.size.width
    check(edge in 1 until extent) { "the middle slot must put the edge inside the frame, it sits at $edge" }
    val clip = exported.pixelAlong(0, vertical, reversed)
    val colour = exported.pixelAlong(extent - 1, vertical, reversed)
    withClue("$what the clip ${clip.toList()} and the colour ${colour.toList()} must be told apart") {
      (distance(clip, colour) > 2 * TOLERANCE) shouldBe true
    }

    fun seamOf(frame: TestFrame): Int {
      val luma = frame.bt709Luma()
      val clipLuma = luma.pixelAlong(0, vertical, reversed)[0]
      val colourLuma = luma.pixelAlong(extent - 1, vertical, reversed)[0]
      return (0 until extent).firstOrNull {
        val pixel = luma.pixelAlong(it, vertical, reversed)[0]
        abs(pixel - colourLuma) < abs(pixel - clipLuma)
      } ?: -1
    }
    withClue(
      "$what the edge is $edge, the shown seam sits at ${seamOf(shown)} and the export seam at ${seamOf(exported)}",
    ) {
      seamOf(shown) shouldBe edge
      seamOf(exported) shouldBe edge
    }
    for (d in 0 until extent) {
      if (abs(d - edge) < SEAM_MARGIN) continue
      val a = shown.pixelAlong(d, vertical, reversed)
      val b = exported.pixelAlong(d, vertical, reversed)
      withClue("$what at distance $d of $edge read ${a.toList()} against the export ${b.toList()}") {
        (distance(a, b) <= TOLERANCE) shouldBe true
      }
    }
    listOf(edge - 1, edge).forEach { d ->
      val read = shown.pixelAlong(d, vertical, reversed)
      val sameAsClip = distance(read, clip) <= TOLERANCE
      val sameAsColour = distance(read, colour) <= TOLERANCE
      withClue("$what at distance $d from the edge $edge read ${read.toList()}") {
        (sameAsClip || sameAsColour) shouldBe true
      }
    }
  }

  private val slots: LongRange get() = outputSlotsOf(TimeRange.of(Duration.ZERO, TRANSITION), rate)

  private val middleSlot: Long get() = slots.first + slots.count() / 2

  private fun edgeOf(kind: TransitionKind): Pair<TransitionEdge, Int> {
    val progress = transitionProgressAt(middleSlot, slots, Easing.EaseInOut)
    return when (kind) {
      is TransitionKind.Wipe -> kind.from to wipeEdgePx(progress, extentOf(kind.from))
      is TransitionKind.Slide -> kind.from to slideOffsetPx(progress, extentOf(kind.from))
      is TransitionKind.Push -> kind.from to slideOffsetPx(progress, extentOf(kind.from))
      TransitionKind.Dissolve, is TransitionKind.FadeThrough -> error("not an edged kind: $kind")
    }
  }

  private fun extentOf(from: TransitionEdge): Int =
    if (from == TransitionEdge.Top || from == TransitionEdge.Bottom) FRAME.height else FRAME.width

  private suspend fun edit(kind: TransitionKind): Composition {
    val grey =
      AndroidClipParity.exportedSource(
        compositionOf {
          solid(AuthoredColors.MID_GREY, 1.seconds)
          frame(OutputFrame.Fixed(FRAME))
        },
      )
    return compositionOf {
      clip(grey) { transitionIn(Transition(kind, TRANSITION, Easing.EaseInOut)) }
      fill(Fill.Solid(COLOUR))
      frame(OutputFrame.Fixed(FRAME))
    }
  }

  private suspend fun exportFrame(
    edit: Composition,
    position: Duration,
  ): TestFrame {
    val spec =
      ExportSpec(videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE))
        .withFrameRate(rate)
        .withKeyFrameInterval(outputSlotTime(1, rate))
    val file = export(edit, spec)
    val codes = eightBitFrameCodesCovering(file, position)
    withClue("the export must come back at the frame's own size, the encoder took another") {
      codes.size shouldBe FRAME
    }
    return codes.toLimitedRangeFrame(limitedRangeMatrixOf(file))
  }

  private fun TestFrame.pixelAlong(
    d: Int,
    vertical: Boolean,
    reversed: Boolean,
  ): IntArray {
    val extent = if (vertical) size.height else size.width
    val along = if (reversed) extent - 1 - d else d
    val x = if (vertical) size.width / 2 else along
    val y = if (vertical) along else size.height / 2
    return pixelAt(x, y)
  }

  private fun TestFrame.pixelAt(
    x: Int,
    y: Int,
  ): IntArray {
    val at = (y * size.width + x) * BYTES_PER_PIXEL
    return IntArray(RGB) { pixels[at + it].toInt() and CHANNEL_MASK }
  }

  private fun distance(
    a: IntArray,
    b: IntArray,
  ): Int = a.indices.maxOf { abs(a[it] - b[it]) }

  private suspend fun Media3ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
    suspendCancellableCoroutine { continuation ->
      val handle: Cancellable =
        requestThumbnail(request) { result ->
          if (!continuation.isActive) return@requestThumbnail
          when (result) {
            is FrameResult.Success -> continuation.resume(result)
            is FrameResult.Failure -> continuation.resume(fail("the thumbnail failed: ${result.error.message}"))
          }
        }
      continuation.invokeOnCancellation { handle.cancel() }
    }

  private val MIDDLE: Duration get() = outputSlotTime(middleSlot, rate)

  private companion object {
    val FRAME = Size(272, 160)
    val COLOUR = ArgbColor(0xFF2060C0.toInt())
    val TRANSITION = 400.milliseconds
    const val TOLERANCE = 4
    const val SEAM_MARGIN = 3
    const val BYTES_PER_PIXEL = 4
    const val RGB = 3
    const val CHANNEL_MASK = 0xFF
  }
}
