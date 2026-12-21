package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.chain.videoTrack
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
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
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleHdrWipeHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a PQ wipe and push pick each side's codes on a kept grade`() =
    runTest(timeout = TIMEOUT) { assertPicked(HdrTransfer.Pq) }

  @Test
  fun `a PQ wipe and push pick a translucent solid's codes on a kept grade`() =
    runTest(timeout = TIMEOUT) { assertPicked(HdrTransfer.Pq, solidPartner = true) }

  @Test
  fun `an HLG wipe and push pick each side's codes on a kept grade`() =
    runTest(timeout = TIMEOUT) { assertPicked(HdrTransfer.Hlg) }

  @Test
  fun `an HLG wipe and push pick a translucent solid's codes on a kept grade`() =
    runTest(timeout = TIMEOUT) { assertPicked(HdrTransfer.Hlg, solidPartner = true) }

  private suspend fun assertPicked(
    transfer: HdrTransfer,
    solidPartner: Boolean = false,
  ) {
    val source = MediaSource.ofPath(hdrFixture(transfer))

    fun timeline(kind: TransitionKind?): Composition =
      compositionOf {
        clip(source) {
          trim(Duration.ZERO, 1.seconds)
          effects { crop(AspectRatio.Square, Fit.Crop) }
        }
        if (solidPartner) {
          solid(TRANSLUCENT, 1.seconds) { if (kind != null) transitionIn(kind, WINDOW) }
        } else {
          clip(source) {
            trim(Duration.ZERO, 1.seconds)
            if (kind != null) transitionIn(kind, WINDOW)
          }
        }
        fill(Fill.Solid(FILL))
      }

    val tag = if (solidPartner) "$transfer-solid" else "$transfer"
    withExport(timeline(null), "$tag-plain") { plain ->
      listOf(
        TransitionKind.Wipe(TransitionEdge.Top),
        TransitionKind.Push(TransitionEdge.Start),
        TransitionKind.Slide(TransitionEdge.Start),
      ).forEach { kind ->
        val edit = timeline(kind)
        val window = windowOf(edit)
        if (!solidPartner) {
          withContext(Dispatchers.Default) { resolvedOf(edit).toAvComposition() }.drawnByCompositor shouldBe true
        }
        withExport(edit, "$tag-${kind::class.simpleName}") { read -> assertSeam(read, plain, window, kind) }
      }
    }
  }

  private fun assertSeam(
    read: Read,
    plain: Read,
    window: ResolvedTransition,
    kind: TransitionKind,
  ) {
    val slot = window.slots.first + window.slots.count() / 2 - 1
    val progress = transitionProgressAt(slot, window.slots, window.easing)
    val drawn = read.frame(slot)
    val earlier = plain.frame(slot)
    val later = plain.frame(FIRST_FRAMES + slot - window.slots.first)
    val what = "$kind at slot $slot"

    when (kind) {
      is TransitionKind.Wipe -> {
        val edge = wipeEdgePx(progress, HEIGHT)
        val across = WIPE_COLUMNS
        assertLine(
          drawn.rowMean(edge - 1, across),
          later.rowMean(edge - 1, across),
          earlier.rowMean(edge - 1, across),
          what,
        )
        assertLine(drawn.rowMean(edge, across), earlier.rowMean(edge, across), later.rowMean(edge, across), what)
        assertCodes(drawn.codes(WIPE_COLUMN, edge - CLEAR), later.codes(WIPE_COLUMN, edge - CLEAR), "$what inside")
        assertCodes(drawn.codes(WIPE_COLUMN, edge + CLEAR), earlier.codes(WIPE_COLUMN, edge + CLEAR), "$what outside")
      }
      is TransitionKind.Push -> {
        val offset = slideOffsetPx(progress, WIDTH)
        val rows = PUSH_ROWS
        assertLine(
          drawn.columnMean(offset - 1, rows),
          later.columnMean(WIDTH - 1, rows),
          earlier.columnMean(offset - 1, rows),
          what,
        )
        assertLine(drawn.columnMean(offset, rows), earlier.columnMean(0, rows), later.columnMean(WIDTH - 1, rows), what)
        assertCodes(drawn.codes(offset - CLEAR, PUSH_ROW), later.codes(WIDTH - CLEAR, PUSH_ROW), "$what incoming")
        assertCodes(drawn.codes(offset + CLEAR, PUSH_ROW), earlier.codes(CLEAR, PUSH_ROW), "$what outgoing")
      }
      is TransitionKind.Slide -> {
        val offset = slideOffsetPx(progress, WIDTH)
        val rows = PUSH_ROWS
        assertLine(
          drawn.columnMean(offset - 1, rows),
          later.columnMean(WIDTH - 1, rows),
          earlier.columnMean(offset - 1, rows),
          what,
        )
        assertLine(
          drawn.columnMean(offset, rows),
          earlier.columnMean(offset, rows),
          later.columnMean(WIDTH - 1, rows),
          what,
        )
        assertCodes(drawn.codes(offset - CLEAR, PUSH_ROW), later.codes(WIDTH - CLEAR, PUSH_ROW), "$what incoming")
        assertCodes(drawn.codes(offset + CLEAR, PUSH_ROW), earlier.codes(offset + CLEAR, PUSH_ROW), "$what outgoing")
      }
      else -> {
        error("$kind is not drawn here")
      }
    }
  }

  private fun assertLine(
    read: Int,
    expected: Int,
    wrong: Int,
    what: String,
  ) {
    withClue("$what: the other side must miss by more than twice the tolerance, $expected against $wrong") {
      (abs(expected - wrong) > 2 * HDR_CODE_TOLERANCE).shouldBeTrue()
    }
    withClue("$what: the seam line read $read against $expected") {
      (abs(read - expected) <= HDR_CODE_TOLERANCE).shouldBeTrue()
    }
  }

  private fun assertCodes(
    read: List<Int>,
    expected: List<Int>,
    what: String,
  ) {
    withClue("$what read $read against $expected") {
      read.indices.all { abs(read[it] - expected[it]) <= HDR_CODE_TOLERANCE }.shouldBeTrue()
    }
  }

  private fun HdrFrameProbe.codes(
    x: Int,
    y: Int,
  ): List<Int> = codesAt((x + HALF_PIXEL) / WIDTH, (y + HALF_PIXEL) / HEIGHT)

  private fun HdrFrameProbe.rowMean(
    y: Int,
    columns: IntRange,
  ): Int = (columns.sumOf { codes(it, y)[0] } + columns.count() / 2) / columns.count()

  private fun HdrFrameProbe.columnMean(
    x: Int,
    rows: IntRange,
  ): Int = (rows.sumOf { codes(x, it)[0] } + rows.count() / 2) / rows.count()

  private suspend fun resolvedOf(composition: Composition): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, SPEC)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun windowOf(composition: Composition): ResolvedTransition =
    checkNotNull(
      resolvedOf(composition)
        .videoTrack
        ?.clips
        .orEmpty()[1]
        .transitionIn,
    )

  private suspend fun withExport(
    composition: Composition,
    name: String,
    body: suspend (Read) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-hdr-wipe-$name.mp4"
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
    fun frame(slot: Long): HdrFrameProbe =
      hdrFrameOf(path, times[slot.toInt()]) ?: error("could not decode slot $slot of $path")
  }

  private companion object {
    const val RATE = 30
    const val FIRST_FRAMES = 30L
    const val WIDTH = 320
    const val HEIGHT = 180
    const val HDR_CODE_TOLERANCE = 4
    const val CLEAR = 8
    const val WIPE_COLUMN = 32
    const val PUSH_ROW = 90
    const val HALF_PIXEL = 0.5f
    val WIPE_COLUMNS = 24..40
    val PUSH_ROWS = 60..120
    val FILL = ArgbColor(0xFF0000FFL)
    val TRANSLUCENT = ArgbColor(0x80FF2000L)
    val WINDOW = 400.milliseconds
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        hdr = HdrMode.KeepHdr,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(FrameRate.of(RATE))
  }
}
