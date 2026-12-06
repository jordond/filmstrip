package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.chain.videoTrack
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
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
class AppleWipeHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a wipe from each edge reveals the incoming clip up to the shared edge`() =
    runTest(timeout = TIMEOUT) { TransitionEdge.entries.forEach { assertPair(TransitionKind.Wipe(it)) } }

  @Test
  fun `a slide from each edge carries the incoming clip in by the shared offset`() =
    runTest(timeout = TIMEOUT) { TransitionEdge.entries.forEach { assertPair(TransitionKind.Slide(it)) } }

  @Test
  fun `a push from each edge carries both clips by the shared offset`() =
    runTest(timeout = TIMEOUT) { TransitionEdge.entries.forEach { assertPair(TransitionKind.Push(it)) } }

  @Test
  fun `a still wipes slides and pushes into a clip by the shared geometry`() =
    runTest(timeout = TIMEOUT) {
      val still = ImageSource.ofPath(rampPhotoFixture("filmstrip-apple-wipe-still", SIZE, STILL_LEFT, STILL_RIGHT))
      val dark = patternClip(DARK, "dark", FLAT_FRAMES)
      listOf(
        TransitionKind.Wipe(TransitionEdge.Bottom),
        TransitionKind.Slide(TransitionEdge.End),
        TransitionKind.Push(TransitionEdge.Start),
      ).forEach { kind ->
        fun edit(drawn: TransitionKind?): Composition =
          compositionOf {
            image(still, 1.seconds)
            clip(dark) {
              trim(Duration.ZERO, 1.seconds)
              if (drawn != null) transitionIn(drawn, WINDOW)
            }
          }
        val window = windowOf(edit(kind), clip = 1)
        val later = WipeSide.Plain(FLAT_SECOND - window.slots.first)
        assertDrawn(edit(kind), edit(null), "still-${nameOf(kind)}", window, WipeSide.Plain(0), later)
      }
    }

  @Test
  fun `a clip wipes and pushes into a translucent solid by the shared geometry`() =
    runTest(timeout = TIMEOUT) {
      val bright = patternClip(BRIGHT, "bright", FLAT_FRAMES)
      listOf(TransitionKind.Wipe(TransitionEdge.End), TransitionKind.Push(TransitionEdge.Bottom)).forEach { kind ->
        fun edit(drawn: TransitionKind?): Composition =
          compositionOf {
            clip(bright) { trim(Duration.ZERO, 1.seconds) }
            solid(TRANSLUCENT, 1.seconds) { if (drawn != null) transitionIn(drawn, WINDOW) }
          }
        val window = windowOf(edit(kind), clip = 1)
        val later = WipeSide.Plain(FLAT_SECOND - window.slots.first)
        assertDrawn(
          edit(kind),
          edit(null),
          "solid-${nameOf(kind)}",
          window,
          WipeSide.Plain(0),
          later,
          pinsEarlier = true,
        )
      }
    }

  @Test
  fun `a tone mapped hdr clip wipes and pushes into an sdr clip by the shared geometry`() =
    runTest(timeout = TIMEOUT) {
      val hdr = MediaSource.ofPath(hdrFixture(HdrTransfer.Pq))
      val middle = patternClip(MIDDLE, "middle", FLAT_FRAMES)
      listOf(TransitionKind.Wipe(TransitionEdge.Top), TransitionKind.Push(TransitionEdge.Bottom)).forEach { kind ->
        fun edit(drawn: TransitionKind?): Composition =
          compositionOf {
            clip(hdr) { trim(Duration.ZERO, 1.seconds) }
            clip(middle) {
              trim(Duration.ZERO, 1.seconds)
              if (drawn != null) transitionIn(drawn, WINDOW)
            }
          }
        val window = windowOf(edit(kind), clip = 1, spec = MAPPED)
        val later = WipeSide.Plain(FLAT_SECOND - window.slots.first)
        assertDrawn(
          edit(kind),
          edit(null),
          "mapped-${nameOf(kind)}",
          window,
          WipeSide.Plain(0),
          later,
          pinsEarlier = true,
          spec = MAPPED,
        )
      }
    }

  @Test
  fun `a clip wipes slides and pushes in from the fill colour and out to it`() =
    runTest(timeout = TIMEOUT) {
      val bright = patternClip(BRIGHT, "bright-long", LONG_FRAMES)
      listOf(
        TransitionKind.Wipe(TransitionEdge.Top) to TransitionKind.Wipe(TransitionEdge.End),
        TransitionKind.Slide(TransitionEdge.Start) to TransitionKind.Slide(TransitionEdge.Bottom),
        TransitionKind.Push(TransitionEdge.End) to TransitionKind.Push(TransitionEdge.Top),
      ).forEach { (into, out) ->
        fun edit(drawn: Boolean): Composition =
          compositionOf {
            clip(bright) {
              trim(Duration.ZERO, 2.seconds)
              if (drawn) {
                transitionIn(into, WINDOW)
                transitionOut(out, WINDOW)
              }
            }
            fill(Fill.Solid(FILL))
          }
        val entering = windowOf(edit(true), clip = 0)
        val leaving = windowOf(edit(true), clip = 0, out = true)
        val clip = WipeSide.Plain(0)
        val plain = edit(false)
        assertDrawn(edit(true), plain, "colour-in-${nameOf(into)}", entering, WipeSide.Colour(colourOf(entering)), clip)
        assertDrawn(edit(true), plain, "colour-out-${nameOf(out)}", leaving, clip, WipeSide.Colour(colourOf(leaving)))
      }
    }

  @Test
  fun `a frame one slot outside a push reads as the same edit without the transition`() =
    runTest(timeout = TIMEOUT) {
      val edit = pair(TransitionKind.Push(TransitionEdge.Start))
      val window = windowOf(edit, clip = 1)
      val before = window.slots.first - 1
      val after = window.slots.last + 1

      withExport(pair(null), "route-plain") { plain ->
        withExport(edit, "route") { read ->
          val incomingInPlain = FLAT_SECOND + after - window.slots.first
          POINTS.forEach { (x, y) ->
            val outgoing = plain.probe(before).average(x, y)
            val incoming = plain.probe(incomingInPlain).average(x, y)
            withClue("a wrong side must miss by more than twice the route tolerance at $x $y") {
              (widest(outgoing, incoming) > 2 * ROUTE_TOLERANCE).shouldBeTrue()
            }
            assertNear(read.probe(before).average(x, y), outgoing, "slot $before at $x $y", ROUTE_TOLERANCE)
            assertNear(read.probe(after).average(x, y), incoming, "slot $after at $x $y", ROUTE_TOLERANCE)
          }
        }
      }
    }

  @Test
  fun `a thumbnail half a slot either side of a wipe's window is the frame of the slot covering it`() =
    runTest(timeout = TIMEOUT) {
      val edit = pair(TransitionKind.Wipe(TransitionEdge.Start))
      val window = windowOf(edit, clip = 1)
      val lowered = withContext(Dispatchers.Default) { resolvedOf(edit).toAvComposition() }
      val plain = withContext(Dispatchers.Default) { resolvedOf(pair(null)).toAvComposition() }
      val later = WipeSide.Plain(FLAT_SECOND - window.slots.first)
      val first = window.slots.first
      val after = window.slots.last + 1
      listOf(first, after).forEach { edge ->
        listOf(-JUST_UNDER_HALF_SLOT, JUST_UNDER_HALF_SLOT).forEach { offset ->
          val at = outputSlotTime(edge, RATE) + offset
          val covering = coveringSlot(at)
          val expected = drawnAt(window, covering, plain, later)
          val differing =
            when {
              edge == after -> after - 2
              covering < edge -> edge
              else -> edge - 1
            }
          val neighbour = drawnAt(window, differing, plain, later)
          assertApart(expected, neighbour, RAW_TOLERANCE, "slot $covering against slot $differing")
          assertFrameNear(lowered.lumaAt(at), expected, RAW_TOLERANCE, "the frame at $at covered by slot $covering")
        }
      }
      lowered.chainFailure().shouldBeNull()
    }

  private suspend fun assertPair(kind: TransitionKind) {
    val edit = pair(kind)
    val window = windowOf(edit, clip = 1)
    val later = WipeSide.Plain(FLAT_SECOND - window.slots.first)
    assertDrawn(edit, pair(null), "pair-${nameOf(kind)}", window, WipeSide.Plain(0), later, pinsEarlier = true)
  }

  private suspend fun assertDrawn(
    edit: Composition,
    plain: Composition,
    name: String,
    window: ResolvedTransition,
    earlier: WipeSide,
    later: WipeSide,
    pinsEarlier: Boolean = false,
    spec: ExportSpec = SPEC,
  ) {
    val lowered = withContext(Dispatchers.Default) { resolvedOf(edit, spec).toAvComposition() }
    val bare = withContext(Dispatchers.Default) { resolvedOf(plain, spec).toAvComposition() }
    val from = window.kind.from
    val extent = from.extentIn(SIZE)
    withExport(plain, "$name-plain", spec) { plainRead ->
      withExport(edit, name, spec) { read ->
        val raw = { slot: Long -> lowered.lumaAt(outputSlotTime(slot, RATE)) }
        val bareRaw = { slot: Long -> bare.lumaAt(outputSlotTime(slot, RATE)) }
        val bareExport = { slot: Long -> plainRead.probe(slot).luma() }

        slotsOf(window, extent).forEach { slot ->
          val px = pxAt(window, slot, extent)
          val what = "$name at slot $slot with ${window.kind} at $px px"
          val rawEarlier = earlier.lumaOf(slot, bareRaw)
          val rawLater = later.lumaOf(slot, bareRaw)

          val expected = drawn(window.kind, px, px, rawEarlier, rawLater)
          alternativesOf(window.kind, px, pinsEarlier).forEach { (laterPx, earlierPx) ->
            val wrong = drawn(window.kind, laterPx, earlierPx, rawEarlier, rawLater)
            assertApart(expected, wrong, RAW_TOLERANCE, "$what against $laterPx and $earlierPx px")
          }
          assertFrameNear(raw(slot), expected, RAW_TOLERANCE, "$what drawn")

          val exportEarlier = earlier.lumaOf(slot, bareExport)
          val exportLater = later.lumaOf(slot, bareExport)
          val exported = read.probe(slot).luma()
          val wanted = drawn(window.kind, px, px, exportEarlier, exportLater)
          seamOf(from, px).forEach { line ->
            val off =
              listOf(px - 1, px + 1).maxOf { wrongPx ->
                val wrong = drawn(window.kind, wrongPx, wrongPx, exportEarlier, exportLater)
                abs(wrong.lineMean(from, line) - wanted.lineMean(from, line))
              }
            withClue("$what: line $line must move by more than twice the read tolerance a pixel either way") {
              (off > 2 * READ_TOLERANCE).shouldBeTrue()
            }
            val got = exported.lineMean(from, line)
            val want = wanted.lineMean(from, line)
            withClue("$what exported line $line read $got against $want") {
              (abs(got - want) <= READ_TOLERANCE).shouldBeTrue()
            }
          }
        }
      }
    }
    lowered.chainFailure().shouldBeNull()
  }

  private fun drawnAt(
    window: ResolvedTransition,
    slot: Long,
    plain: AvComposition,
    later: WipeSide,
  ): Luma {
    val px = pxAt(window, slot, window.kind.from.extentIn(SIZE))
    val read = { at: Long -> plain.lumaAt(outputSlotTime(at, RATE)) }
    return drawn(window.kind, px, px, read(slot), later.lumaOf(slot, read))
  }

  private fun pxAt(
    window: ResolvedTransition,
    slot: Long,
    extent: Int,
  ): Int {
    val progress = transitionProgressAt(slot, window.slots, window.easing)
    return if (window.kind is TransitionKind.Wipe) wipeEdgePx(progress, extent) else slideOffsetPx(progress, extent)
  }

  private fun slotsOf(
    window: ResolvedTransition,
    extent: Int,
  ): List<Long> {
    val first = window.slots.first
    val count = window.slots.last - first + 1
    val inside = window.slots.filter { pxAt(window, it, extent) in 1 until extent }
    val third = inside.minBy { abs(it - (first + count / 3)) }
    val twoThirds = inside.minBy { abs(it - (first + count * 2 / 3)) }
    val odd =
      inside
        .filter { it != third && it != twoThirds && pxAt(window, it, extent) % 2 == 1 }
        .minBy { abs(it - (first + count / 2)) }
    return listOf(third, odd, twoThirds)
  }

  private fun alternativesOf(
    kind: TransitionKind,
    px: Int,
    pinsEarlier: Boolean,
  ): List<Pair<Int, Int>> {
    val shifted = listOf(px - 1 to px - 1, px + 1 to px + 1)
    val pushed = kind is TransitionKind.Push && pinsEarlier
    return if (pushed) shifted + listOf(px to px - 1, px to px + 1) else shifted
  }

  private fun seamOf(
    from: TransitionEdge,
    px: Int,
  ): List<Int> {
    val start = if (from == TransitionEdge.Start || from == TransitionEdge.Top) px else from.extentIn(SIZE) - px
    return listOf(start - 1, start)
  }

  private fun nameOf(kind: TransitionKind): String = "${kind::class.simpleName}-${kind.from}".lowercase()

  private fun colourOf(window: ResolvedTransition): ArgbColor = (window.partner as TransitionPartner.Colour).color

  private fun coveringSlot(at: Duration): Long {
    val nearest = outputSlotOf(at, RATE)
    return if (outputSlotTime(nearest, RATE) > at) nearest - 1 else nearest
  }

  private suspend fun pair(kind: TransitionKind?): Composition {
    val bright = patternClip(BRIGHT, "bright", FLAT_FRAMES)
    val dark = patternClip(DARK, "dark", FLAT_FRAMES)
    return compositionOf {
      clip(bright) { trim(Duration.ZERO, 1.seconds) }
      clip(dark) {
        trim(Duration.ZERO, 1.seconds)
        if (kind != null) transitionIn(kind, WINDOW)
      }
    }
  }

  private suspend fun patternClip(
    base: Int,
    name: String,
    frames: Int,
  ): MediaSource {
    val path = TestScratch.directory + "filmstrip-apple-wipe-source-$name.mp4"
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
      withContext(Dispatchers.Default) {
        writePatternClip(path, frames, SIZE.width, SIZE.height) { x, y ->
          val checker = if ((x / CELL + y / CELL) % 2 == 0) CHECKER else 0
          val grey = base + COLUMN_RISE * x / SIZE.width + ROW_RISE * y / SIZE.height + checker
          Triple(grey, grey, grey)
        }
      }
    }
    return MediaSource.ofPath(path)
  }

  private suspend fun withExport(
    composition: Composition,
    name: String,
    spec: ExportSpec = SPEC,
    body: suspend (WipeRead) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-wipe-$name.mp4"
    filmstrip.exportOrFail(composition, spec, path)
    try {
      body(WipeRead(path, videoSamplesOf(path).map { it.at }))
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private suspend fun resolvedOf(
    composition: Composition,
    spec: ExportSpec = SPEC,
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
    clip: Int,
    out: Boolean = false,
    spec: ExportSpec = SPEC,
  ): ResolvedTransition {
    val laid = resolvedOf(composition, spec).videoTrack?.clips.orEmpty()[clip]
    return checkNotNull(if (out) laid.transitionOut else laid.transitionIn)
  }

  private companion object {
    const val RATE_FPS = 30
    const val FLAT_FRAMES = 36
    const val LONG_FRAMES = 66
    const val FLAT_SECOND = 30L
    const val BRIGHT = 140
    const val DARK = 15
    const val MIDDLE = 40
    const val CELL = 4
    const val CHECKER = 30
    const val COLUMN_RISE = 40
    const val ROW_RISE = 30
    const val RAW_TOLERANCE = 2
    const val READ_TOLERANCE = 4
    const val ROUTE_TOLERANCE = 2
    val RATE = FrameRate.of(RATE_FPS)
    val SIZE = WIPE_SIZE
    val STILL_LEFT = Triple(150, 150, 150)
    val STILL_RIGHT = Triple(240, 240, 240)
    val FILL = ArgbColor(0xFF3C3C3CL)
    val TRANSLUCENT = ArgbColor(0x80FF2000L)
    val POINTS = listOf(0.25f to 0.25f, 0.5f to 0.5f, 0.75f to 0.75f)
    val WINDOW = 800.milliseconds
    val JUST_UNDER_HALF_SLOT: Duration = outputSlotTime(1, RATE) / 2 - 1.milliseconds
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(RATE)
    val MAPPED = SPEC.withHdr(HdrMode.ToneMapToSdr)
  }
}
