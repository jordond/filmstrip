package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.encodesHdr
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.webcodecs.BrowserHdrMediaTest.Companion.CHROMA_TOLERANCE
import dev.jordond.filmstrip.webcodecs.BrowserHdrMediaTest.Companion.LUMA_TOLERANCE
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalFilmstripApi::class)
class BrowserWipeMediaTest : BrowserWipeCase() {
  @Test
  fun aWipeFromEachEdgeRevealsTheIncomingClipUpToTheSharedEdge() =
    runTest(timeout = TIMEOUT) { TransitionEdge.entries.forEach { assertPair(TransitionKind.Wipe(it)) } }

  @Test
  fun aSlideFromEachEdgeCarriesTheIncomingClipInByTheSharedOffset() =
    runTest(timeout = TIMEOUT) { TransitionEdge.entries.forEach { assertPair(TransitionKind.Slide(it)) } }

  @Test
  fun aPushFromEachEdgeCarriesBothClipsByTheSharedOffset() =
    runTest(timeout = TIMEOUT) { TransitionEdge.entries.forEach { assertPair(TransitionKind.Push(it)) } }

  @Test
  fun aPushAtAnOddOffsetLeavesNoGapAndNoDoubledLine() =
    runTest(timeout = TIMEOUT) {
      listOf(TransitionEdge.End, TransitionEdge.Top).forEach { from ->
        withRun(pair(TransitionKind.Push(from))) { run ->
          val edge = run.edgeOf(1)
          val slot = middleSlotsOf(edge).first { pxAt(edge, it) % 2 == 1 }
          assertDrawn(edge, slot, run.sourceOf(0, slot), run.sourceOf(1, slot), run, "an odd push from $from", true)
        }
      }
    }

  @Test
  fun aSolidWipesSlidesAndPushesIntoAClipByTheSharedGeometry() =
    runTest(timeout = TIMEOUT) {
      listOf(
        TransitionKind.Wipe(TransitionEdge.Bottom),
        TransitionKind.Slide(TransitionEdge.End),
        TransitionKind.Push(TransitionEdge.Start),
      ).forEach { kind ->
        val solid = Clip(MediaSource.Solid(SOLID, SOLID_LENGTH), effects = listOf(Brightness(SOLID_GAIN)))
        val composition =
          Composition(
            tracks = listOf(Track(listOf(solid, Clip(laterClip()).withTransitionIn(kind)))),
            audio = AudioSpec.Remove,
          )
        withRun(composition) { run ->
          val edge = run.edgeOf(1)
          edge.partner.shouldBeInstanceOf<TransitionPartner.Clip>()
          val graded = run.exported(0)
          middleSlotsOf(edge).forEach { slot ->
            assertDrawn(edge, slot, graded, run.sourceOf(1, slot), run, "a solid into a clip")
          }
        }
      }
    }

  @Test
  fun aClipWipesSlidesAndPushesInFromTheFillAndOutToIt() =
    runTest(timeout = TIMEOUT) {
      listOf(
        TransitionKind.Wipe(TransitionEdge.Top) to TransitionKind.Wipe(TransitionEdge.End),
        TransitionKind.Slide(TransitionEdge.Start) to TransitionKind.Slide(TransitionEdge.Bottom),
        TransitionKind.Push(TransitionEdge.End) to TransitionKind.Push(TransitionEdge.Top),
      ).forEach { (into, out) ->
        val clip =
          Clip(laterClip())
            .withTransitionIn(Transition(into, WINDOW))
            .withTransitionOut(Transition(out, WINDOW))
        val composition = Composition(listOf(Track(listOf(clip))), audio = AudioSpec.Remove, fill = Fill.Solid(FILL))
        withRun(composition) { run ->
          val entering = run.edgeOf(0)
          val leaving = run.edgeOf(0, out = true)
          entering.partner.shouldBeInstanceOf<TransitionPartner.Colour>()
          leaving.partner.shouldBeInstanceOf<TransitionPartner.Colour>()
          val fill = colourSide(FILL)
          middleSlotsOf(entering).forEach { slot ->
            assertDrawn(entering, slot, fill, run.sourceOf(0, slot), run, "the fill into the clip")
          }
          middleSlotsOf(leaving).forEach { slot ->
            assertDrawn(leaving, slot, run.sourceOf(0, slot), fill, run, "the clip out to the fill", true)
          }
        }
      }
    }

  @Test
  fun aFrameOneSlotOutsideAPushEqualsTheSameEditWithNoTransition() =
    runTest(timeout = TIMEOUT) {
      val kind = TransitionKind.Push(TransitionEdge.Start)
      withRun(pair(null)) { plain ->
        withRun(pair(kind)) { run ->
          val edge = run.edgeOf(1)
          val before = edge.slots.first - 1
          val after = edge.slots.last + 1
          val incomingInPlain = FRAMES + after - edge.slots.first
          val outgoing = lineOf(kind.from, plain.exported(before))
          val incoming = lineOf(kind.from, plain.exported(incomingInPlain))
          withClue("the two clips cannot be told apart") {
            (outgoing.indices.maxOf { outgoing[it].distanceTo(incoming[it]) } > 2 * ENCODE) shouldBe true
          }
          assertLine(lineOf(kind.from, run.shown(before)), lineOf(kind.from, plain.shown(before)), "slot $before")
          assertLine(
            lineOf(kind.from, run.shown(after)),
            lineOf(kind.from, plain.shown(incomingInPlain)),
            "slot $after",
          )
          listOf(before to outgoing, after to incoming).forEach { (slot, line) ->
            val middle = WIDTH / 2
            withClue("slot $slot exported against the same edit with no transition") {
              lineOf(kind.from, run.exported(slot))[middle].isNear(line[middle], ENCODE) shouldBe true
            }
          }
        }
      }
    }

  @Test
  fun aWipeOnAKeptPqGradePicksEachSidesCodesAtTheSharedEdge() =
    runTest(timeout = TIMEOUT) { assertKeptHdr(HdrTransfer.Pq, TransitionKind.Wipe(TransitionEdge.Top)) }

  @Test
  fun aSlideOnAKeptPqGradeCarriesTheIncomingCodesInByTheSharedOffset() =
    runTest(timeout = TIMEOUT) { assertKeptHdr(HdrTransfer.Pq, TransitionKind.Slide(TransitionEdge.Bottom)) }

  @Test
  fun aPushOnAKeptHlgGradeCarriesBothSidesCodesByTheSharedOffset() =
    runTest(timeout = TIMEOUT) { assertKeptHdr(HdrTransfer.Hlg, TransitionKind.Push(TransitionEdge.Top)) }

  @Test
  fun aPushOfPqClipsToneMappedToSdrDrawsThePlansOwnSidesByTheSharedOffset() =
    runTest(timeout = TIMEOUT) {
      if (!webCodecsFilmstrip().encodesHdr()) return@runTest

      val kind = TransitionKind.Push(TransitionEdge.Bottom)
      val clipA = twoToneClipOf(HdrTransfer.Pq, GREY_A)
      val clipB = twoToneClipOf(HdrTransfer.Pq, GREY_B)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(clipA), Clip(clipB).withTransitionIn(kind)))),
          audio = AudioSpec.Remove,
        )
      withRun(composition, TONE_MAPPED_SPEC, decodesSources = false) { run ->
        val edge = run.edgeOf(1)
        val earlier = run.exported(edge.slots.first - 1)
        val later = run.exported(edge.slots.last + 1)
        middleSlotsOf(edge).forEach { slot ->
          assertDrawn(edge, slot, earlier, later, run, "PQ tone mapped to SDR")
        }
      }
    }

  private suspend fun assertKeptHdr(
    transfer: HdrTransfer,
    kind: TransitionKind,
  ) {
    if (!webCodecsFilmstrip().encodesHdr()) return

    assertKeptHdrSeam(transfer, kind)
    assertKeptHdrMove(transfer, kind)
  }

  private fun keptHdrPair(
    clipA: MediaSource,
    clipB: MediaSource,
    kind: TransitionKind,
  ): Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(clipA), Clip(clipB).withTransitionIn(Transition(kind, WINDOW))))),
      audio = AudioSpec.Remove,
    )

  private suspend fun assertKeptHdrSeam(
    transfer: HdrTransfer,
    kind: TransitionKind,
  ) {
    val clipA = MediaSource.ofBytes(makeHdrClip(transfer, WIDTH, HEIGHT, FRAMES, RATE) { FLAT_A })
    val clipB = MediaSource.ofBytes(makeHdrClip(transfer, WIDTH, HEIGHT, FRAMES, RATE) { FLAT_B })
    val codesA = decodeTenBitFrames(clipA, transfer).first().codesAt(HALF, HALF)
    val codesB = decodeTenBitFrames(clipB, transfer).first().codesAt(HALF, HALF)
    val composition = keptHdrPair(clipA, clipB, kind)
    val plan = resolve(composition, HDR_SPEC)
    val edge =
      plan.tracks
        .first()
        .clips[1]
        .transitionIn
        .shouldNotBeNull()
    val success = exportOf(composition, MediaSink.Uri(""), HDR_SPEC)
    success.info.video
      .shouldNotBeNull()
      .hdrTransfer shouldBe transfer
    val frames = decodeTenBitFrames(outputOf(success), transfer)
    val preview = plan.toBrowserPreview(composition)
    withClue("the two sides cannot be told apart") {
      (abs(codesA[0] - codesB[0]) > 2 * LUMA_TOLERANCE) shouldBe true
    }
    try {
      middleSlotsOf(edge).forEach { slot ->
        val px = pxAt(edge, slot)
        val raw = preview.codesAt(outputSlotTime(slot, RATE)).shouldNotBeNull()
        (px - 2..px + 1).forEach { distance ->
          val row = kind.from.rowAt(distance)
          val expected = if (distance < px) codesB else codesA
          val shown = IntArray(CODES) { raw.codes[(row * raw.size.width + WIDTH / 2) * CODES + it].toInt() }
          withClue("$transfer $kind slot $slot at $px px: row $row previewed ${shown.toList()}") {
            (abs(shown[0] - expected[0]) <= LUMA_TOLERANCE) shouldBe true
          }
        }
        listOf(px - 2, px + 1).forEach { distance ->
          val row = kind.from.rowAt(distance)
          val expected = if (distance < px) codesB else codesA
          val read = frames[slot.toInt()].codesAt(HALF, (row + HALF) / HEIGHT)
          withClue("$transfer $kind slot $slot at $px px: row $row exported ${read.toList()}") {
            (abs(read[0] - expected[0]) <= LUMA_TOLERANCE) shouldBe true
            (abs(read[1] - expected[1]) <= CHROMA_TOLERANCE) shouldBe true
            (abs(read[2] - expected[2]) <= CHROMA_TOLERANCE) shouldBe true
          }
        }
      }
    } finally {
      preview.release()
    }
  }

  private suspend fun assertKeptHdrMove(
    transfer: HdrTransfer,
    kind: TransitionKind,
  ) {
    val clipA = twoToneClipOf(transfer, HDR_A, WARM)
    val clipB = twoToneClipOf(transfer, HDR_B, WARM)
    val sourceA = decodeTenBitFrames(clipA, transfer).first()
    val sourceB = decodeTenBitFrames(clipB, transfer).first()
    val composition = keptHdrPair(clipA, clipB, kind)
    val plan = resolve(composition, HDR_SPEC)
    val edge =
      plan.tracks
        .first()
        .clips[1]
        .transitionIn
        .shouldNotBeNull()
    val preview = plan.toBrowserPreview(composition)
    val sourceRow = { pick: SourceRow ->
      (if (pick.later) sourceB else sourceA).codesAt(HALF, (pick.row + HALF) / HEIGHT)
    }
    try {
      middleSlotsOf(edge).forEach { slot ->
        val px = pxAt(edge, slot)
        val what = "$transfer $kind at slot $slot and $px px"
        val picks = List(HEIGHT) { rowOf(kind, it, px) }
        val expected = picks.map(sourceRow)
        val previewed = (0 until HEIGHT).filter { picks[it].clearOfTheToneEdge() }
        if (kind !is TransitionKind.Wipe) {
          val asWipe = List(HEIGHT) { sourceRow(rowOf(TransitionKind.Wipe(kind.from), it, px)) }
          withClue("$what: the previewed rows cannot tell the move from a wipe at the same edge") {
            (previewed.maxOf { abs(asWipe[it][0] - expected[it][0]) } > 2 * LUMA_TOLERANCE) shouldBe true
          }
        }
        val raw = preview.codesAt(outputSlotTime(slot, RATE)).shouldNotBeNull()
        previewed.forEach { row ->
          val shown = IntArray(CODES) { raw.codes[(row * raw.size.width + WIDTH / 2) * CODES + it].toInt() }
          withClue("$what: row $row previewed ${shown.toList()} not ${expected[row].toList()}") {
            (abs(shown[0] - expected[row][0]) <= LUMA_TOLERANCE) shouldBe true
          }
        }
      }
    } finally {
      preview.release()
    }
  }

  private class SourceRow(
    val later: Boolean,
    val row: Int,
  ) {
    fun clearOfTheToneEdge(): Boolean =
      (row - RING_ROWS..row + RING_ROWS).all { it !in 0 until HEIGHT || (it < TONE_EDGE_ROW) == (row < TONE_EDGE_ROW) }
  }

  private fun TransitionEdge.rowAt(distance: Int): Int =
    when (this) {
      TransitionEdge.Top -> distance
      TransitionEdge.Bottom -> HEIGHT - 1 - distance
      else -> error("$this moves along columns, the HDR fixture varies by row")
    }

  private fun rowOf(
    kind: TransitionKind,
    row: Int,
    px: Int,
  ): SourceRow {
    val from = kind.from
    val distance = from.rowAt(row)
    return if (distance < px) {
      SourceRow(true, from.rowAt(if (kind is TransitionKind.Wipe) distance else distance + HEIGHT - px))
    } else {
      SourceRow(false, from.rowAt(if (kind is TransitionKind.Push) distance - px else distance))
    }
  }

  private suspend fun twoToneClipOf(
    transfer: HdrTransfer,
    tones: Pair<Float, Float>,
    tint: FloatArray = GREY,
  ): MediaSource =
    MediaSource.ofBytes(makeHdrClip(transfer, WIDTH, HEIGHT, FRAMES, RATE) { twoToneOf(tones, it, tint) })

  private fun twoToneOf(
    tones: Pair<Float, Float>,
    row: Int,
    tint: FloatArray = GREY,
  ): FloatArray {
    val nits = if (row < TONE_EDGE_ROW) tones.first else tones.second
    return FloatArray(tint.size) { nits * tint[it] }
  }

  private suspend fun assertPair(kind: TransitionKind) {
    withRun(pair(kind)) { run ->
      val edge = run.edgeOf(1)
      edge.partner.shouldBeInstanceOf<TransitionPartner.Clip>()
      middleSlotsOf(edge).forEach { slot ->
        assertDrawn(edge, slot, run.sourceOf(0, slot), run.sourceOf(1, slot), run, "a clip pair", true)
      }
    }
  }

  private companion object {
    val TIMEOUT = 5.minutes
    val SOLID = ArgbColor(0xFF3C3C3C)
    val SOLID_LENGTH = 800.milliseconds
    const val SOLID_GAIN = 0.8f
    const val CODES = 3
    val FLAT_A = floatArrayOf(200f, 160f, 120f)
    val FLAT_B = floatArrayOf(500f, 400f, 300f)
    val HDR_A = 60f to 300f
    val HDR_B = 500f to 1000f
    val GREY_A = 10f to 80f
    val GREY_B = 120f to 400f
    val WARM = floatArrayOf(1f, 0.8f, 0.6f)
    val GREY = floatArrayOf(1f, 1f, 1f)
    const val TONE_EDGE_ROW = 12
    const val RING_ROWS = 4
    val HDR_SPEC =
      ExportSpec(
        videoRate = VideoRate.Fixed(MEASURING_BITRATE),
        audioCodec = AudioCodec.None,
        frameRate = RATE,
        hdr = HdrMode.KeepHdr,
      )
    val TONE_MAPPED_SPEC = SPEC.withHdr(HdrMode.ToneMapToSdr)
  }
}
